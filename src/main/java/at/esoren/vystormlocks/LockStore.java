package at.esoren.vystormlocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.Executor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Protected blocks and chest buddies, backed by region files or a legacy snapshot. A block key is {@code worldUUID:x:y:z}. Passwords
 * are kept only as salted SHA-256 hashes. Server thread; tested without a server.
 */
final class LockStore {
    /**
     * What everybody without full access (owner, buddy, guest, password) may do with a locked container (1.9.0):
     * nothing ({@link #PRIVATE}, the default), put items in but take none out ({@link #DEPOSIT}, a donation chest), or
     * look inside without changing anything ({@link #VIEW}).
     */
    enum Access {
        PRIVATE, DEPOSIT, VIEW;

        /** The word in locks.yml, the command and the language keys. */
        String id() { return name().toLowerCase(Locale.ROOT); }

        /** The access of a saved word; anything unknown (an older or broken file) is the safe {@link #PRIVATE}. */
        static Access of(String id) {
            if (id != null) for (Access access : values()) if (access.id().equalsIgnoreCase(id.trim())) return access;
            return PRIVATE;
        }

        /** The next mode of the menu's cycle button. */
        Access next() { return values()[(ordinal() + 1) % values().length]; }
    }

    /** A protected block: owner and optional password (salt + hash, both Base64; null = none). */
    record Lock(UUID owner, String salt, String hash, int rememberMinutes, Set<UUID> guests, UUID passwordRevision, Access access) {
        Lock(UUID owner, String salt, String hash, int minutes, Set<UUID> guests, UUID passwordRevision) {
            this(owner, salt, hash, minutes, guests, passwordRevision, Access.PRIVATE);
        }
        Lock(UUID owner, String salt, String hash, int minutes, Set<UUID> guests) {
            this(owner, salt, hash, minutes, guests, UUID.randomUUID());
        }
        boolean sameGrant(Lock grant) { return grant != null && passwordRevision.equals(grant.passwordRevision()); }
        Lock(UUID owner, String salt, String hash) { this(owner, salt, hash, 0, Set.of()); }
        Lock {
            guests = Set.copyOf(guests);
            if (access == null) access = Access.PRIVATE;
            if (rememberMinutes < 0 || rememberMinutes > 60) throw new IllegalArgumentException("Invalid password duration");
        }
        boolean hasPassword() { return hash != null; }
        boolean matches(String password) {
            return hash != null && password != null && MessageDigest.isEqual(
                    Base64.getDecoder().decode(hash), digest(Base64.getDecoder().decode(salt), password));
        }
        Lock withPassword(String password) {
            if (password == null) return new Lock(owner, null, null, rememberMinutes, guests, UUID.randomUUID(), access);
            byte[] s = new byte[16];
            new SecureRandom().nextBytes(s);
            return new Lock(owner, Base64.getEncoder().encodeToString(s), Base64.getEncoder().encodeToString(digest(s, password)), rememberMinutes, guests,
                    UUID.randomUUID(), access);
        }
        /** The same lock with another access for everybody else; password grants stay valid. */
        Lock withAccess(Access access) { return new Lock(owner, salt, hash, rememberMinutes, guests, passwordRevision, access); }
    }

    static byte[] digest(byte[] salt, String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt);
            return md.digest(password.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static String key(UUID world, int x, int y, int z) { return world + ":" + x + ":" + y + ":" + z; }

    final Path file;
    SplitLockStore split;
    Path repairPart;
    String startupProblem;
    interface Writer {
        void write(Path file, YamlConfiguration yaml) throws IOException;
    }

    final LockHistory history;
    final Writer files;
    // Folia: hoppers and players in different regions read these from several threads at once. Reads go to the
    // concurrent maps without a lock; every change (rare: a player locks, unlocks or edits) is synchronized on the
    // store, so the journal sequence and the maps change together.
    private final Set<String> reserved = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Lock> locks = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> buddies = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> notices = new java.util.concurrent.ConcurrentHashMap<>();

    Set<UUID> notices(UUID buddy) { return Set.copyOf(notices.getOrDefault(buddy, Set.of())); }

    Set<UUID> sharedBy(UUID buddy) {
        Set<UUID> owners = new HashSet<>();
        buddies.forEach((owner, ids) -> { if (ids.contains(buddy)) owners.add(owner); });
        return owners;
    }

    synchronized void notified(UUID owner, UUID buddy) throws IOException {
        if (!notices(buddy).contains(owner)) return;
        record("notified", owner.toString(), buddy.toString());
        clearNotice(owner, buddy);
        changed();
    }

    private void clearNotice(UUID owner, UUID buddy) {
        Set<UUID> pending = notices.get(buddy);
        if (pending != null && pending.remove(owner) && pending.isEmpty()) notices.remove(buddy);
    }

    /** The keys of the locks per chunk ({@code worldUUID:chunkX:chunkZ}), so a bulk edit looks at one chunk's locks only (1.5.1). */
    private final Map<String, Set<String>> chunks = new java.util.concurrent.ConcurrentHashMap<>();

    /** @param files Core's file part, {@code api.data().files()} */
    LockStore(Path file, Writer files) { this(file, files, null); }

    final java.util.logging.Logger logger;
    /** The YAML error the file had when it was read; the file is copied aside before the first write (1.3.1). */
    String problem;
    boolean recoveryRequired;
    boolean recoveryRequired() { return recoveryRequired || split != null && split.hasDamage(); }
    boolean recoveryRequired(String key) { return recoveryRequired || split != null && split.blocked(key); }
    private void checkWritable(String key) throws IOException {
        if (recoveryRequired(key)) throw new IOException("Lock storage needs repair.");
    }

    LockStore(Path file, Writer files, java.util.logging.Logger logger) {
        this(file, files, logger, true);
    }

    LockStore(Path file, Writer files, java.util.logging.Logger logger, boolean loadExisting) {
        this.file = file;
        this.history = new LockHistory(file, logger);
        this.files = files;
        this.logger = logger;
        if (!loadExisting) return;
        if (Files.isRegularFile(file) || Files.isRegularFile(lastGood())) {
            load(file);
            if (problem == null && !Files.exists(lastGood()) && file.getFileName().toString().equals("locks.yml")) try {
                LockStore.saveYaml(lastGood(), yaml(snapshot()));
            } catch (IOException failure) {
                if (logger != null) logger.warning("Cannot initialize the recovery snapshot: " + failure);
            }
        }
        replayJournal();
    }

    private void load(Path file) {
        if (!Files.isRegularFile(file)) file = lastGood();
        try { loadRecords(readYaml(file)); }
        catch (IOException invalid) {
            problem = invalid.getMessage();
            if (logger != null) logger.severe(file.getFileName() + ": " + problem);
            try {
                loadRecords(readYaml(lastGood()));
                if (logger != null) logger.warning("Loading locks and buddies from " + lastGood().getFileName());
            } catch (IOException missingBackup) {
                recoveryRequired = true;
                if (logger != null) logger.severe("Protection is in recovery mode. Supply locks.repaired.yml and run /vlockadmin restore.");
            }
        }
    }

    static YamlConfiguration readYaml(Path path) throws IOException {
        var yaml = new YamlConfiguration();
        try { yaml.load(path.toFile()); }
        catch (org.bukkit.configuration.InvalidConfigurationException invalid) {
            throw new IOException(YamlCheck.describe(invalid.getMessage()), invalid);
        }
        return yaml;
    }

    private static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("Invalid UUID");
        return id;
    }

    static boolean validKey(String key) {
        String[] parts = key.split(":", -1);
        if (parts.length != 4) return false;
        try {
            uuid(parts[0]);
            for (int i = 1; i < 4; i++) Integer.parseInt(parts[i]);
            return true;
        } catch (IllegalArgumentException invalid) { return false; }
    }

    void loadRecords(YamlConfiguration yaml) {
        if (yaml.contains("public-containers") && !yaml.isList("public-containers")) rejected("public-containers");
        for (String key : yaml.getStringList("public-containers")) {
            if (validKey(key)) reserved.add(key); else rejected("public-containers");
        }
        sequence = yaml.getLong("journal-sequence");
        ConfigurationSection l = yaml.getConfigurationSection("locks");
        if (l == null && yaml.contains("locks")) rejected("locks");
        if (l != null) for (String key : l.getKeys(false)) {
            ConfigurationSection s = l.getConfigurationSection(key);
            if (s == null) { rejected("locks." + key); continue; }
            try {
                String plain = key.replace('|', ':');
                if (!validKey(plain)) throw new IllegalArgumentException();
                UUID owner = uuid(s.getString("owner", ""));
                String salt = s.getString("salt"), hash = s.getString("hash");
                if (salt != null || hash != null) {
                    // A damaged password stays unusable. The owner can still manage the lock.
                    try {
                        if (hash == null || salt == null || Base64.getDecoder().decode(hash).length != 32
                                || Base64.getDecoder().decode(salt).length == 0) throw new IllegalArgumentException();
                    } catch (IllegalArgumentException invalid) {
                        rejected("locks." + key + ".password");
                        hash = null;
                        salt = null;
                    }
                }
                Set<UUID> guests = new HashSet<>();
                for (String id : s.getStringList("guests")) {
                    try { guests.add(uuid(id)); }
                    catch (IllegalArgumentException invalid) { rejected("locks." + key + ".guests"); }
                }
                int remember = s.getInt("remember-minutes", 0);
                if (remember < 0 || remember > 60) { rejected("locks." + key + ".remember-minutes"); remember = 0; }
                locks.put(plain, new Lock(owner, salt, hash, remember, guests, UUID.randomUUID(), Access.of(s.getString("access"))));
                index(plain);
            }
            catch (IllegalArgumentException broken) { rejected("locks." + key); }
        }
        ConfigurationSection b = yaml.getConfigurationSection("buddies");
        if (b == null && yaml.contains("buddies")) rejected("buddies");
        if (b != null) for (String owner : b.getKeys(false)) {
            try {
                Set<UUID> set = new java.util.concurrent.CopyOnWriteArraySet<>();
                UUID ownerId = uuid(owner);
                if (!b.isList(owner)) rejected("buddies." + owner);
                for (String id : b.getStringList(owner)) {
                    try { set.add(uuid(id)); }
                    catch (IllegalArgumentException broken) { rejected("buddies." + owner); }
                }
                if (!set.isEmpty()) buddies.put(ownerId, set);
            } catch (IllegalArgumentException broken) { rejected("buddies." + owner); }
        }
        ConfigurationSection pending = yaml.getConfigurationSection("notices");
        if (pending == null && yaml.contains("notices")) rejected("notices");
        if (pending != null) for (String id : pending.getKeys(false)) {
            for (String ownerId : pending.getStringList(id)) {
                try {
                    UUID owner = uuid(ownerId), buddy = uuid(id);
                    if (isBuddy(owner, buddy)) notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
                } catch (IllegalArgumentException invalid) { rejected("notices." + id); }
            }
        }
    }

    LockStore readRepair() throws IOException {
        if (startupProblem != null) throw new IOException(startupProblem);
        Path part = split == null ? null : split.partToRepair();
        Path input = part == null ? file.resolveSibling("locks.repaired.yml") : SplitLockStore.repairPath(part);
        if (!Files.isRegularFile(input)) throw new IOException("Missing " + input.getFileName());
        YamlConfiguration repair = readYaml(input);
        Set<String> fields = Set.of("storage-part", "journal-sequence", "locks", "buddies", "notices", "public-containers");
        if (!fields.containsAll(repair.getKeys(false))) throw new IOException("Unrecognized sections in " + input.getFileName());
        LockStore candidate = new LockStore(input, files, logger, false);
        candidate.loadRecords(repair);
        if (candidate.problem != null) throw new IOException(input.getFileName() + ": " + candidate.problem);
        if (part != null) {
            if (repair.contains("storage-part") && !split.label(part).equals(repair.getString("storage-part")))
                throw new IOException("Wrong storage-part for " + part);
            split.validate(part, candidate.snapshot());
        }
        candidate.repairPart = part;
        candidate.reviewedAt = revision;
        return candidate;
    }

    private long revision, reviewedAt;
    private long writtenSequence = -1;

    synchronized void restore(LockStore candidate) throws IOException {
        if (candidate.reviewedAt != revision) throw new IOException("Locks changed during review. Repeat the preview.");
        synchronized (writing) {
            if (candidate.repairPart != null) {
                Path part = candidate.repairPart;
                var all = snapshot();
                LockStore.saveYaml(part.resolveSibling(part.getFileName() + ".before-restore"), yaml(split.extract(part, all)));
                split.replacePart(all, part, candidate.snapshot());
                replace(all, part);
                return;
            }
            // Save current ownership, including journaled changes, before replacement.
            LockStore.saveYaml(file.resolveSibling("locks.before-restore.yml"), yaml(snapshot()));
            if (recoveryRequired && Files.isDirectory(journal())) {
                Path preserved = file.resolveSibling("locks.journal.broken-" + UUID.randomUUID());
                Files.createDirectory(preserved);
                try (var entries = Files.list(journal())) {
                    for (Path path : entries.toList()) Files.copy(path, preserved.resolve(path.getFileName()));
                }
                replace(candidate.snapshot());
                try (var entries = Files.list(journal())) {
                    for (Path path : entries.toList()) Files.deleteIfExists(path);
                }
            } else replace(candidate.snapshot());
        }
    }

    boolean reserved(String key) { return reserved.contains(key); }

    synchronized void reserve(List<String> keys, boolean enabled) throws IOException {
        for (String key : keys) checkWritable(key);
        var data = snapshot();
        for (String key : keys) {
            if (locks.containsKey(key)) throw new IOException("Container already has an owner.");
            if (enabled) data.reserved().add(key); else data.reserved().remove(key);
        }
        replace(data);
    }

    synchronized void share(Map<String, Lock> reviewed, UUID guest, boolean grant) throws IOException {
        for (String key : reviewed.keySet()) checkWritable(key);
        var data = snapshot();
        for (var entry : reviewed.entrySet()) {
            var lock = entry.getValue();
            if (locks.get(entry.getKey()) != lock) throw new IOException("Selection changed. Select the containers again.");
            Set<UUID> guests = new HashSet<>(lock.guests());
            if (grant) guests.add(guest); else guests.remove(guest);
            data.locks().put(entry.getKey(), new Lock(lock.owner(), lock.salt(), lock.hash(), lock.rememberMinutes(), guests, lock.passwordRevision(), lock.access()));
        }
        replace(data);
    }

    synchronized void transfer(Map<String, Lock> reviewed, UUID successor) throws IOException {
        for (String key : reviewed.keySet()) checkWritable(key);
        for (var entry : reviewed.entrySet())
            if (locks.get(entry.getKey()) != entry.getValue()) throw new IOException("Selection changed. Repeat the preview.");
        var data = snapshot();
        reviewed.forEach((key, lock) -> data.locks().put(key, new Lock(successor, lock.salt(), lock.hash(), lock.rememberMinutes(), lock.guests(), UUID.randomUUID(), lock.access())));
        replace(data);
    }

    private void replace(Snapshot data) throws IOException { replace(data, null); }

    private void replace(Snapshot data, Path repaired) throws IOException {
        synchronized (writing) {
            var restored = new Snapshot(++sequence, data.locks(), data.buddies(), data.notices(), data.reserved());
            if (split == null) savePrimary(yaml(restored));
            else split.save(restored, repaired, true);
            writtenSequence = sequence;
            recoveryRequired = false;
            locks.clear();
            chunks.clear();
            buddies.clear();
            notices.clear();
            reserved.clear();
            merge(data);
            owners = null;
            revision++;
            dirty.set(split != null && split.pendingTransaction());
            if (split != null) return;
            try {
                LockStore.saveYaml(lastGood(), yaml(restored));
                retireJournal(sequence);
            } catch (IOException failure) {
                dirty.set(true);
                saveProblem = failure.toString();
                if (logger != null) logger.warning("Cannot finish recovery snapshot: " + failure);
            }
        }
    }

    private Path lastGood() { return file.resolveSibling(file.getFileName() + ".last-good"); }

    private void rejected(String path) {
        problem = "invalid record at " + path;
        if (logger != null) logger.warning(problem + " in " + file.getFileName());
    }

    Optional<Lock> get(String key) { return Optional.ofNullable(locks.get(key)); }
    Set<String> keys() { return Set.copyOf(locks.keySet()); }
    int size() { return locks.size(); }
    /** Containers one player protected (placeholders; walks every lock, so callers cache it). */
    int count(UUID owner) { int n = 0; for (Lock lock : locks.values()) if (lock.owner().equals(owner)) n++; return n; }

    /** Protected blocks per owner (the ranking {@code locks:containers}); counted again only after a lock changed. */
    private volatile Map<UUID, Integer> owners;

    Map<UUID, Integer> owners() {
        Map<UUID, Integer> current = owners;
        if (current == null) {
            Map<UUID, Integer> counted = new HashMap<>();
            for (Lock lock : locks.values()) counted.merge(lock.owner(), 1, Integer::sum);
            owners = current = Collections.unmodifiableMap(counted);
        }
        return current;
    }

    void put(String key, Lock lock) throws IOException { put(key, lock, "system", "lock-update"); }

    synchronized void put(String key, Lock lock, String actor, String action) throws IOException {
        record("put-access", key, lock.owner().toString(), lock.salt(), lock.hash(), Integer.toString(lock.rememberMinutes()),
                String.join(",", lock.guests().stream().map(UUID::toString).toList()), lock.access().id());
        locks.put(key, lock);
        index(key);
        owners = null;
        changed();
        history.add(action, actor, key);
    }

    boolean remove(String key) throws IOException { return remove(key, "system"); }

    synchronized boolean remove(String key, String actor) throws IOException {
        if (!locks.containsKey(key)) return false;
        record("remove", key);
        locks.remove(key);
        unindex(key);
        owners = null;
        changed();
        history.add("remove", actor, key);
        return true;
    }

    /** Chunk key of a block key, or null when the key is not {@code world:x:y:z}. */
    private static String chunkOf(String key) {
        String[] p = key.split(":");
        if (p.length != 4) return null;
        try { return p[0] + ":" + (Integer.parseInt(p[1]) >> 4) + ":" + (Integer.parseInt(p[3]) >> 4); }
        catch (NumberFormatException broken) { return null; }
    }

    private void index(String key) {
        String chunk = chunkOf(key);
        if (chunk != null) chunks.computeIfAbsent(chunk, c -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(key);
    }

    private void unindex(String key) {
        String chunk = chunkOf(key);
        Set<String> set = chunk == null ? null : chunks.get(chunk);
        if (set != null && set.remove(key) && set.isEmpty()) chunks.remove(chunk);
    }

    /** The keys of the locks inside one chunk, a copy (empty for most chunks); no world access. */
    List<String> keysIn(UUID world, int chunkX, int chunkZ) {
        Set<String> set = chunks.get(world + ":" + chunkX + ":" + chunkZ);
        return set == null ? List.of() : List.copyOf(set);
    }

    Set<UUID> buddies(UUID owner) { return Collections.unmodifiableSet(buddies.getOrDefault(owner, Set.of())); }
    boolean isBuddy(UUID owner, UUID player) { return buddies.getOrDefault(owner, Set.of()).contains(player); }
    synchronized boolean addBuddy(UUID owner, UUID buddy) throws IOException {
        if (isBuddy(owner, buddy)) return false;
        record("addBuddy", owner.toString(), buddy.toString());
        buddies.computeIfAbsent(owner, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(buddy);
        notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
        changed();
        return true;
    }
    synchronized boolean removeBuddy(UUID owner, UUID buddy) throws IOException {
        Set<UUID> set = buddies.get(owner);
        if (set == null || !set.contains(buddy)) return false;
        record("removeBuddy", owner.toString(), buddy.toString());
        set.remove(buddy);
        clearNotice(owner, buddy);
        if (set.isEmpty()) buddies.remove(owner);
        changed(); return true;
    }

    // Each completed journal file represents one acknowledged mutation. A snapshot only retires the
    // entries it contains, so the writer can run concurrently with new mutations on the server thread.
    long sequence;
    private Path journal() { return file.resolveSibling(file.getFileName() + ".journal"); }

    private void record(String... fields) throws IOException {
        if (recoveryRequired) throw new IOException("Lock storage needs repair.");
        Path destination = journal();
        Path part = null;
        if (split != null) {
            part = switch (fields[0]) {
                case "put-access", "remove" -> split.region(fields[1]);
                default -> split.players;
            };
            split.check(part);
            destination = part.resolveSibling(part.getFileName() + ".journal");
        }
        if (writer == null && split == null) return;
        Path directory = Files.createDirectories(destination);
        Path temporary = Files.createTempFile(directory, "entry-", ".tmp");
        try {
            try (var stream = new java.io.FileOutputStream(temporary.toFile());
                 var data = new java.io.DataOutputStream(stream)) {
                for (String field : fields) data.writeUTF(field == null ? "" : field);
                data.flush();
                stream.getChannel().force(true);
            }
            Files.move(temporary, directory.resolve(String.format(Locale.ROOT, "%020d.entry", ++sequence)),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            if (part != null) split.journaled(part, sequence);
        } finally { Files.deleteIfExists(temporary); }
    }

    void replayJournal() {
        if (!Files.isDirectory(journal())) return;
        try (var entries = Files.list(journal())) {
            for (Path path : entries.filter(p -> p.getFileName().toString().endsWith(".entry")).sorted().toList()) {
                long number = entryNumber(path);
                if (number <= sequence) continue;
                sequence = number;
                try (var data = new java.io.DataInputStream(Files.newInputStream(path))) {
                    String operation = data.readUTF(), key = data.readUTF();
                    switch (operation) {
                        case "put", "put-access" -> {
                            UUID owner = UUID.fromString(data.readUTF());
                            String salt = data.readUTF(), hash = data.readUTF();
                            int minutes = 0;
                            Set<UUID> guests = new HashSet<>();
                            Access access = Access.PRIVATE;
                            if (operation.equals("put-access")) {
                                minutes = Integer.parseInt(data.readUTF());
                                String guestIds = data.readUTF();
                                if (!guestIds.isEmpty()) for (String id : guestIds.split(",")) guests.add(UUID.fromString(id));
                                // the access mode came with 1.9.0 as a last field; entries of older versions end before it
                                try { access = Access.of(data.readUTF()); } catch (java.io.EOFException olderEntry) { access = Access.PRIVATE; }
                            }
                            locks.put(key, new Lock(owner, salt.isEmpty() ? null : salt, hash.isEmpty() ? null : hash, minutes, guests,
                                    UUID.randomUUID(), access));
                            index(key);
                        }
                        case "remove" -> { locks.remove(key); unindex(key); }
                        case "addBuddy" -> {
                            UUID owner = UUID.fromString(key), buddy = UUID.fromString(data.readUTF());
                            buddies.computeIfAbsent(owner, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(buddy);
                            notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
                        }
                        case "notified" -> clearNotice(UUID.fromString(key), UUID.fromString(data.readUTF()));
                        case "removeBuddy" -> {
                            UUID buddy = UUID.fromString(data.readUTF());
                            Set<UUID> set = buddies.get(UUID.fromString(key));
                            if (set != null) set.remove(buddy);
                            clearNotice(UUID.fromString(key), buddy);
                        }
                        default -> throw new IOException("Unknown journal operation");
                    }
                }
                dirty.set(true);
            }
        } catch (IOException | IllegalArgumentException bad) {
            recoveryRequired = true;
            if (logger != null) logger.severe("Cannot replay " + journal() + ". A reviewed restore is required: " + bad);
            // Reserve every allocated sequence, including entries after a damaged one. An explicit restore
            // supersedes them all and retains the damaged journal for inspection.
            try (var entries = Files.list(journal())) {
                for (Path path : entries.filter(p -> p.getFileName().toString().matches("[0-9]{20}\\.entry")).toList())
                    sequence = Math.max(sequence, entryNumber(path));
            } catch (IOException | NumberFormatException unavailable) {
                if (logger != null) logger.warning("Cannot inspect remaining journal entries: " + unavailable);
            }
        }
    }

    private static long entryNumber(Path path) {
        String name = path.getFileName().toString();
        return Long.parseLong(name.substring(0, name.length() - ".entry".length()));
    }

    private void retireJournal(long through) throws IOException { retireJournal(journal(), through); }

    static void retireJournal(Path journal, long through) throws IOException {
        if (through == 0 || !Files.isDirectory(journal)) return;
        try (var entries = Files.list(journal)) {
            for (Path path : entries.filter(p -> p.getFileName().toString().endsWith(".entry")).toList())
                if (path.getFileName().toString().matches("[0-9]{20}\\.entry") && entryNumber(path) <= through)
                    Files.deleteIfExists(path);
        }
    }

    /** The writer of deferred saves; null = every change is written at once (the behaviour before 1.3.2). */
    private Executor writer;
    /** Changes since the last copy handed to the writer (set again when a write failed, so the next flush retries). */
    final java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
    private final Object writing = new Object();

    /** The state to write: copies taken on the server thread. */
    record Snapshot(long sequence, Map<String, Lock> locks, Map<UUID, List<UUID>> buddies, Map<UUID, List<UUID>> notices, Set<String> reserved) {}

    /**
     * Switches to deferred writes: changes are written by {@link #flush()} on {@code writer}, which must run the
     * tasks one after another in the order given (a single thread).
     */
    LockStore deferWrites(Executor writer) { this.writer = writer; return this; }
    boolean deferred() { return writer != null; }

    /** Whether there are changes that no write has picked up yet. */
    boolean pending() { return dirty.get(); }

    private void changed() throws IOException {
        revision++;
        if (writer == null) {
            dirty.set(true);
            write(snapshot());
            dirty.set(false);
        }
        else dirty.set(true);
    }

    void merge(Snapshot data) {
        locks.putAll(data.locks());
        data.locks().keySet().forEach(this::index);
        data.buddies().forEach((id, ids) -> buddies.put(id, new java.util.concurrent.CopyOnWriteArraySet<>(ids)));
        data.notices().forEach((id, ids) -> notices.put(id, new java.util.concurrent.CopyOnWriteArraySet<>(ids)));
        reserved.addAll(data.reserved());
    }

    synchronized Snapshot snapshot() {
        Map<UUID, List<UUID>> b = new LinkedHashMap<>();
        buddies.forEach((owner, set) -> b.put(owner, List.copyOf(set)));
        Map<UUID, List<UUID>> pending = new HashMap<>();
        notices.forEach((id, ids) -> pending.put(id, List.copyOf(ids)));
        return new Snapshot(sequence, new HashMap<>(locks), b, pending, new HashSet<>(reserved));
    }

    /** Server thread, called every few seconds: hands the changes since the last call to the writer. */
    synchronized void flush() {
        Executor current = writer;
        if (recoveryRequired || current == null || !dirty.getAndSet(false)) return;
        Snapshot snapshot = snapshot();
        try { current.execute(() -> writeLogged(snapshot)); }
        catch (java.util.concurrent.RejectedExecutionException stopped) { writeLogged(snapshot); }
    }

    /**
     * Server thread, at plugin stop: waits for the writer (up to 30 seconds), then writes the changes that are left on
     * this thread. Later changes are written at once.
     */
    synchronized void close() {
        Executor current = writer;
        writer = null;
        if (current instanceof java.util.concurrent.ExecutorService service) {
            service.shutdown();
            try {
                if (!service.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS) && logger != null)
                    logger.warning("Saving locks.yml took longer than 30 seconds; writing the current locks now.");
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if (!recoveryRequired && dirty.getAndSet(false)) writeLogged(snapshot());
    }

    private volatile String saveProblem;
    String saveProblem() {
        String damage = split == null ? null : split.status();
        if (damage != null) return damage;
        if (startupProblem != null) return startupProblem;
        return saveProblem;
    }

    private void writeLogged(Snapshot snapshot) {
        try {
            write(snapshot);
            if (saveProblem != null && logger != null) logger.info("Saving locks.yml has recovered.");
            saveProblem = null;
        }
        catch (IOException | RuntimeException failure) {
            dirty.set(true);
            if (saveProblem == null && logger != null) logger.warning("Cannot save locks.yml: " + failure.getMessage() + ". The locks stay in memory; the next save tries again.");
            saveProblem = failure.toString();
        }
    }

    static YamlConfiguration yaml(Snapshot snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (!snapshot.reserved().isEmpty()) yaml.set("public-containers", snapshot.reserved().stream().sorted().toList());
        if (snapshot.sequence() > 0) yaml.set("journal-sequence", snapshot.sequence());
        snapshot.locks().forEach((key, lock) -> {
            String path = "locks." + key.replace(':', '|');
            yaml.set(path + ".owner", lock.owner().toString());
            if (lock.rememberMinutes() > 0) yaml.set(path + ".remember-minutes", lock.rememberMinutes());
            if (!lock.guests().isEmpty()) yaml.set(path + ".guests", lock.guests().stream().map(UUID::toString).toList());
            if (lock.access() != Access.PRIVATE) yaml.set(path + ".access", lock.access().id());
            if (lock.hasPassword()) { yaml.set(path + ".salt", lock.salt()); yaml.set(path + ".hash", lock.hash()); }
        });
        snapshot.buddies().forEach((owner, list) -> yaml.set("buddies." + owner, list.stream().map(UUID::toString).toList()));
        snapshot.notices().forEach((buddy, owners) -> yaml.set("notices." + buddy, owners.stream().map(UUID::toString).toList()));
        return yaml;
    }

    private void write(Snapshot snapshot) throws IOException {
        // Install queued reviewed edits one part per lock, so a reviewed edit on the server thread never waits long.
        if (split != null) while (true) synchronized (writing) { if (!split.installStep()) break; }
        synchronized (writing) {
            if (snapshot.sequence() < writtenSequence) return;
            if (split != null) {
                split.save(snapshot, null, false);
                writtenSequence = snapshot.sequence();
                return;
            }
            YamlConfiguration yaml = yaml(snapshot);
            savePrimary(yaml);
            writtenSequence = snapshot.sequence();
            LockStore.saveYaml(lastGood(), yaml);
            retireJournal(snapshot.sequence());
        }
    }

    void savePrimary(YamlConfiguration yaml) throws IOException {
        Files.createDirectories(file.getParent());
        if (problem != null && Files.exists(file)) YamlCheck.backup(file.toFile(), logger);
        files.write(file, yaml);
        try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        problem = null;
    }

    /** Writes a YAML file through a temporary file, synced and moved into place; a ".last-good" copy is checked first. */
    static void saveYaml(Path file, YamlConfiguration yaml) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), "locks-", ".tmp");
        try {
            yaml.save(tmp.toFile());
            if (file.getFileName().toString().endsWith(".last-good")) {
                String problem = YamlCheck.problem(tmp.toFile());
                if (problem != null) throw new IOException("Recovery snapshot validation failed: " + problem);
            }
            try (var channel = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
