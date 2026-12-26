package at.esoren.vystormlocks.locks.storage;

import at.esoren.vystormlocks.locks.internal.Lock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executor;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Protected blocks and chest buddies, backed by region files or a legacy snapshot. A block key is {@code worldUUID:x:y:z}. Passwords
 * are kept only as salted SHA-256 hashes. Mutations run on the server thread only. The writer saves detached snapshots.
 * Internal, not API.
 */
public final class LockStore {
    public static String key(UUID world, int x, int y, int z) { return world + ":" + x + ":" + y + ":" + z; }

    final Path file;
    SplitLockStore split;
    Path repairPart;
    public boolean repairsPart() { return repairPart != null; }
    public Path path() { return file; }
    String startupProblem;
    /**
     * Saves an isolated configuration on any thread.
     * Internal, not API.
     */
    public interface Writer {
        void write(Path file, YamlConfiguration yaml) throws IOException;
    }

    public final LockHistory history;
    final Writer files;
    // Folia: hoppers and players in different regions read these from several threads at once. Reads go to the
    // concurrent maps without a lock; every change (rare: a player locks, unlocks or edits) is synchronized on the
    // store, so the journal sequence and the maps change together.
    final Set<String> reserved = java.util.concurrent.ConcurrentHashMap.newKeySet();
    final Map<String, Lock> locks = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Set<UUID>> buddies = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Set<UUID>> notices = new java.util.concurrent.ConcurrentHashMap<>();

    public Set<UUID> notices(UUID buddy) { return Set.copyOf(notices.getOrDefault(buddy, Set.of())); }

    public Set<UUID> sharedBy(UUID buddy) {
        Set<UUID> owners = new HashSet<>();
        buddies.forEach((owner, ids) -> { if (ids.contains(buddy)) owners.add(owner); });
        return owners;
    }

    public synchronized void notified(UUID owner, UUID buddy) throws IOException {
        if (!notices(buddy).contains(owner)) return;
        LockJournal.record(this, "notified", owner.toString(), buddy.toString());
        clearNotice(owner, buddy);
        changed();
    }

    void clearNotice(UUID owner, UUID buddy) {
        Set<UUID> pending = notices.get(buddy);
        if (pending != null && pending.remove(owner) && pending.isEmpty()) notices.remove(buddy);
    }

    /** The keys of the locks per chunk ({@code worldUUID:chunkX:chunkZ}), so a bulk edit looks at one chunk's locks only (1.5.1). */
    final ChunkIndex chunks = new ChunkIndex();

    /**
     * @param files Core's file part, {@code api.data().files()}
     * @param yaml Core's YAML part, {@code api.data().yaml()}: strict reads that name the line and column of an error
     */
    public LockStore(Path file, Writer files, Vystorm.vystorm_core.config.YamlFilesInterface yaml) { this(file, files, null, yaml); }

    final java.util.logging.Logger logger;
    final Vystorm.vystorm_core.config.YamlFilesInterface yaml;
    /** The YAML error the file had when it was read; the file is copied aside before the first write (1.3.1). */
    String problem;
    boolean recoveryRequired;
    public boolean recoveryRequired() { return recoveryRequired || split != null && split.hasDamage(); }
    public boolean recoveryRequired(String key) { return recoveryRequired || split != null && split.blocked(key); }
    private void checkWritable(String key) throws IOException {
        if (recoveryRequired(key)) throw new IOException("Lock storage needs repair.");
    }

    public LockStore(Path file, Writer files, java.util.logging.Logger logger, Vystorm.vystorm_core.config.YamlFilesInterface yaml) {
        this(file, files, logger, yaml, true);
    }

    LockStore(Path file, Writer files, java.util.logging.Logger logger, Vystorm.vystorm_core.config.YamlFilesInterface yaml, boolean loadExisting) {
        this.file = file;
        this.history = new LockHistory(file, logger);
        this.files = files;
        this.logger = logger;
        this.yaml = yaml;
        if (!loadExisting) return;
        if (Files.isRegularFile(file) || Files.isRegularFile(lastGood())) {
            LockYaml.load(this, file);
            if (problem == null && !Files.exists(lastGood()) && file.getFileName().toString().equals("locks.yml")) try {
                LockYaml.saveYaml(lastGood(), LockYaml.yaml(snapshot()));
            } catch (IOException failure) {
                if (logger != null) logger.warning("Cannot initialize the recovery snapshot: " + failure);
            }
        }
        LockJournal.replayJournal(this);
    }

    public LockStore readRepair() throws IOException { return LockYaml.readRepair(this); }

    long revision, reviewedAt;
    private long writtenSequence = -1;

    public synchronized void restore(LockStore candidate) throws IOException {
        if (candidate.reviewedAt != revision) throw new IOException("Locks changed during review. Repeat the preview.");
        synchronized (writing) {
            if (candidate.repairPart != null) {
                Path part = candidate.repairPart;
                var all = snapshot();
                LockYaml.saveYaml(part.resolveSibling(part.getFileName() + ".before-restore"), LockYaml.yaml(split.extract(part, all)));
                split.replacePart(all, part, candidate.snapshot());
                replace(all, part);
                return;
            }
            // Save current ownership, including journaled changes, before replacement.
            LockYaml.saveYaml(file.resolveSibling("locks.before-restore.yml"), LockYaml.yaml(snapshot()));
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

    public boolean reserved(String key) { return reserved.contains(key); }

    public synchronized void reserve(List<String> keys, boolean enabled) throws IOException {
        for (String key : keys) checkWritable(key);
        var data = snapshot();
        for (String key : keys) {
            if (locks.containsKey(key)) throw new IOException("Container already has an owner.");
            if (enabled) data.reserved().add(key); else data.reserved().remove(key);
        }
        replace(data);
    }

    public synchronized void share(Map<String, Lock> reviewed, UUID guest, boolean grant) throws IOException {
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

    public synchronized void transfer(Map<String, Lock> reviewed, UUID successor) throws IOException {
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
            if (split == null) savePrimary(LockYaml.yaml(restored));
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
                LockYaml.saveYaml(lastGood(), LockYaml.yaml(restored));
                LockJournal.retireJournal(journal(), sequence);
            } catch (IOException failure) {
                dirty.set(true);
                saveProblem = failure.toString();
                if (logger != null) logger.warning("Cannot finish recovery snapshot: " + failure);
            }
        }
    }

    Path lastGood() { return file.resolveSibling(file.getFileName() + ".last-good"); }

    void rejected(String path) {
        problem = "invalid record at " + path;
        if (logger != null) logger.warning(problem + " in " + file.getFileName());
    }

    public Optional<Lock> get(String key) { return Optional.ofNullable(locks.get(key)); }
    public Set<String> keys() { return Set.copyOf(locks.keySet()); }
    public int size() { return locks.size(); }
    /** Containers one player protected (placeholders; walks every lock, so callers cache it). */
    public int count(UUID owner) { int n = 0; for (Lock lock : locks.values()) if (lock.owner().equals(owner)) n++; return n; }

    /** Protected blocks per owner (the ranking {@code locks:containers}); counted again only after a lock changed. */
    private volatile Map<UUID, Integer> owners;

    public Map<UUID, Integer> owners() {
        Map<UUID, Integer> current = owners;
        if (current == null) {
            Map<UUID, Integer> counted = new HashMap<>();
            for (Lock lock : locks.values()) counted.merge(lock.owner(), 1, Integer::sum);
            owners = current = Collections.unmodifiableMap(counted);
        }
        return current;
    }

    public void put(String key, Lock lock) throws IOException { put(key, lock, "system", "lock-update"); }

    public synchronized void put(String key, Lock lock, String actor, String action) throws IOException {
        LockJournal.record(this, "put-access", key, lock.owner().toString(), lock.salt(), lock.hash(), Integer.toString(lock.rememberMinutes()),
                String.join(",", lock.guests().stream().map(UUID::toString).toList()), lock.access().id());
        locks.put(key, lock);
        chunks.index(key);
        owners = null;
        changed();
        history.add(action, actor, key);
    }

    public boolean remove(String key) throws IOException { return remove(key, "system"); }

    public synchronized boolean remove(String key, String actor) throws IOException {
        if (!locks.containsKey(key)) return false;
        LockJournal.record(this, "remove", key);
        locks.remove(key);
        chunks.unindex(key);
        owners = null;
        changed();
        history.add("remove", actor, key);
        return true;
    }

    public List<String> keysIn(UUID world, int chunkX, int chunkZ) {
        return chunks.keysIn(world, chunkX, chunkZ);
    }

    public Set<UUID> buddies(UUID owner) { return Collections.unmodifiableSet(buddies.getOrDefault(owner, Set.of())); }
    public boolean isBuddy(UUID owner, UUID player) { return buddies.getOrDefault(owner, Set.of()).contains(player); }
    public synchronized boolean addBuddy(UUID owner, UUID buddy) throws IOException {
        if (isBuddy(owner, buddy)) return false;
        LockJournal.record(this, "addBuddy", owner.toString(), buddy.toString());
        buddies.computeIfAbsent(owner, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(buddy);
        notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
        changed();
        return true;
    }
    public synchronized boolean removeBuddy(UUID owner, UUID buddy) throws IOException {
        Set<UUID> set = buddies.get(owner);
        if (set == null || !set.contains(buddy)) return false;
        LockJournal.record(this, "removeBuddy", owner.toString(), buddy.toString());
        set.remove(buddy);
        clearNotice(owner, buddy);
        if (set.isEmpty()) buddies.remove(owner);
        changed(); return true;
    }

    // Each completed journal file represents one acknowledged mutation. A snapshot only retires the
    // entries it contains, so the writer can run concurrently with new mutations on the server thread.
    long sequence;
    Path journal() { return file.resolveSibling(file.getFileName() + ".journal"); }

    /** The writer of deferred saves; null = every change is written at once (the behaviour before 1.3.2). */
    private Executor writer;
    /** Changes since the last copy handed to the writer (set again when a write failed, so the next flush retries). */
    final java.util.concurrent.atomic.AtomicBoolean dirty = new java.util.concurrent.atomic.AtomicBoolean();
    private final Object writing = new Object();

    /** The state to write: copied on the server thread and handed to the writer on any thread. */
    record Snapshot(long sequence, Map<String, Lock> locks, Map<UUID, List<UUID>> buddies, Map<UUID, List<UUID>> notices, Set<String> reserved) {}

    /**
     * Switches to deferred writes: changes are written by {@link #flush()} on {@code writer}, which must run the
     * tasks one after another in the order given (a single thread).
     */
    public LockStore deferWrites(Executor writer) { this.writer = writer; return this; }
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
        data.locks().keySet().forEach(chunks::index);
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
    public synchronized void flush() {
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
    public synchronized void close() {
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
        history.close();
    }

    private volatile String saveProblem;
    public String saveProblem() {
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
            YamlConfiguration yaml = LockYaml.yaml(snapshot);
            savePrimary(yaml);
            writtenSequence = snapshot.sequence();
            LockYaml.saveYaml(lastGood(), yaml);
            LockJournal.retireJournal(journal(), snapshot.sequence());
        }
    }

    void savePrimary(YamlConfiguration yaml) throws IOException {
        Files.createDirectories(file.getParent());
        if (problem != null && Files.exists(file)) LockYaml.copyAside(file.toFile(), logger);
        files.write(file, yaml);
        try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        problem = null;
    }
}
