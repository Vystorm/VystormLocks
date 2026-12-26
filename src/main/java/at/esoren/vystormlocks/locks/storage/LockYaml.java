package at.esoren.vystormlocks.locks.storage;

import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads lock records and writes snapshots on any thread with exclusive access to the input.
 * Internal, not API.
 */
public final class LockYaml {
    private LockYaml() {}

    static void load(LockStore store, Path file) {
        if (!Files.isRegularFile(file)) file = store.lastGood();
        try { loadRecords(store, readYaml(store.yaml, file)); }
        catch (IOException invalid) {
            store.problem = invalid.getMessage();
            if (store.logger != null) store.logger.severe(file.getFileName() + ": " + store.problem);
            try {
                loadRecords(store, readYaml(store.yaml, store.lastGood()));
                if (store.logger != null) store.logger.warning("Loading locks and buddies from " + store.lastGood().getFileName());
            } catch (IOException missingBackup) {
                store.recoveryRequired = true;
                if (store.logger != null) store.logger.severe("Protection is in recovery mode. Supply locks.repaired.yml and run /vlockadmin restore.");
            }
        }
    }

    static LockStore readRepair(LockStore store) throws IOException {
        if (store.startupProblem != null) throw new IOException(store.startupProblem);
        Path part = store.split == null ? null : store.split.partToRepair();
        Path input = part == null ? store.file.resolveSibling("locks.repaired.yml") : SplitLockStore.repairPath(part);
        if (!Files.isRegularFile(input)) throw new IOException("Missing " + input.getFileName());
        YamlConfiguration repair = readYaml(store.yaml, input);
        Set<String> fields = Set.of("storage-part", "journal-sequence", "locks", "buddies", "notices", "public-containers");
        if (!fields.containsAll(repair.getKeys(false))) throw new IOException("Unrecognized sections in " + input.getFileName());
        LockStore candidate = new LockStore(input, store.files, store.logger, store.yaml, false);
        loadRecords(candidate, repair);
        if (candidate.problem != null) throw new IOException(input.getFileName() + ": " + candidate.problem);
        if (part != null) {
            if (repair.contains("storage-part") && !store.split.label(part).equals(repair.getString("storage-part")))
                throw new IOException("Wrong storage-part for " + part);
            store.split.validate(part, candidate.snapshot());
        }
        candidate.repairPart = part;
        candidate.reviewedAt = store.revision;
        return candidate;
    }

    /** Reads a lock file strictly through Core's YAML part; a YAML error throws with {@code "line L, column C: problem"}. */
    static YamlConfiguration readYaml(Vystorm.vystorm_core.config.YamlFilesInterface strict, Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new java.io.FileNotFoundException(path + " (No such file or directory)");
        try { return strict.loadStrict(path.toFile()); }
        catch (org.bukkit.configuration.InvalidConfigurationException invalid) {
            throw new IOException(invalid.getMessage(), invalid);
        }
    }

    /**
     * Copies a lock file that could not be read (a YAML error or invalid records) to {@code <name>.broken-<yyyyMMdd-HHmmss>}
     * before it is written again, and logs the copy. Core's copy covers YAML errors only, so this one stays.
     */
    static java.io.File copyAside(java.io.File file, java.util.logging.Logger logger) throws IOException {
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        java.io.File copy = new java.io.File(file.getParentFile(), file.getName() + ".broken-" + stamp);
        while (copy.exists()) copy = new java.io.File(file.getParentFile(), file.getName() + ".broken-" + stamp + "-" + UUID.randomUUID());
        Files.copy(file.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        if (logger != null) logger.warning(file.getName() + " had a YAML error; the old file was copied to " + copy.getName() + " before it was written again.");
        return copy;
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

    static void loadRecords(LockStore store, YamlConfiguration yaml) {
        if (yaml.contains("public-containers") && !yaml.isList("public-containers")) store.rejected("public-containers");
        for (String key : yaml.getStringList("public-containers")) {
            if (validKey(key)) store.reserved.add(key); else store.rejected("public-containers");
        }
        store.sequence = yaml.getLong("journal-sequence");
        ConfigurationSection l = yaml.getConfigurationSection("locks");
        if (l == null && yaml.contains("locks")) store.rejected("locks");
        if (l != null) for (String key : l.getKeys(false)) {
            ConfigurationSection s = l.getConfigurationSection(key);
            if (s == null) { store.rejected("locks." + key); continue; }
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
                        store.rejected("locks." + key + ".password");
                        hash = null;
                        salt = null;
                    }
                }
                Set<UUID> guests = new HashSet<>();
                for (String id : s.getStringList("guests")) {
                    try { guests.add(uuid(id)); }
                    catch (IllegalArgumentException invalid) { store.rejected("locks." + key + ".guests"); }
                }
                int remember = s.getInt("remember-minutes", 0);
                if (remember < 0 || remember > 60) { store.rejected("locks." + key + ".remember-minutes"); remember = 0; }
                store.locks.put(plain, new Lock(owner, salt, hash, remember, guests, UUID.randomUUID(), Access.of(s.getString("access"))));
                store.chunks.index(plain);
            }
            catch (IllegalArgumentException broken) { store.rejected("locks." + key); }
        }
        ConfigurationSection b = yaml.getConfigurationSection("buddies");
        if (b == null && yaml.contains("buddies")) store.rejected("buddies");
        if (b != null) for (String owner : b.getKeys(false)) {
            try {
                Set<UUID> set = new java.util.concurrent.CopyOnWriteArraySet<>();
                UUID ownerId = uuid(owner);
                if (!b.isList(owner)) store.rejected("buddies." + owner);
                for (String id : b.getStringList(owner)) {
                    try { set.add(uuid(id)); }
                    catch (IllegalArgumentException broken) { store.rejected("buddies." + owner); }
                }
                if (!set.isEmpty()) store.buddies.put(ownerId, set);
            } catch (IllegalArgumentException broken) { store.rejected("buddies." + owner); }
        }
        ConfigurationSection pending = yaml.getConfigurationSection("notices");
        if (pending == null && yaml.contains("notices")) store.rejected("notices");
        if (pending != null) for (String id : pending.getKeys(false)) {
            for (String ownerId : pending.getStringList(id)) {
                try {
                    UUID owner = uuid(ownerId), buddy = uuid(id);
                    if (store.isBuddy(owner, buddy)) store.notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
                } catch (IllegalArgumentException invalid) { store.rejected("notices." + id); }
            }
        }
    }

    static YamlConfiguration yaml(LockStore.Snapshot snapshot) {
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

    /** Writes a YAML file through a temporary file, synced and moved into place; a ".last-good" copy is checked first. */
    public static void saveYaml(Path file, YamlConfiguration yaml) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), "locks-", ".tmp");
        try {
            yaml.save(tmp.toFile());
            if (file.getFileName().toString().endsWith(".last-good")) {
                try { new YamlConfiguration().load(tmp.toFile()); }
                catch (org.bukkit.configuration.InvalidConfigurationException | RuntimeException invalid) {
                    throw new IOException("Recovery snapshot validation failed: " + invalid.getMessage(), invalid);
                }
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
