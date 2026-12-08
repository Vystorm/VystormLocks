package at.esoren.vystormlocks;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Routes snapshots and the existing write-ahead journal by 512-block region. */
final class SplitLockStore {
    private static final Pattern REGION = Pattern.compile("r\\.-?\\d+\\.-?\\d+\\.yml");
    private final LockStore store;
    private final Path root;
    final Path players;
    private boolean awaitingFirstWrite;
    private volatile String pendingProblem;
    private final Set<Path> preserve = new HashSet<>();
    private final Set<Path> damaged = ConcurrentHashMap.newKeySet();
    private final Map<Path, LockStore.Snapshot> saved = new HashMap<>();
    private final Map<Path, Long> journaled = new ConcurrentHashMap<>();

    private SplitLockStore(Path root, LockStore store) {
        this.root = root;
        this.store = store;
        players = root.resolve("players.yml");
    }

    static LockStore open(Path file, LockStore.Writer writer, Logger logger) {
        LockStore result = new LockStore(file, writer, logger, false);
        Path root = file.resolveSibling("parts");
        try {
            if (Files.notExists(root)) {
                // Publishing parts commits the migration. An unused server may still receive
                // its legacy files offline after its first boot (e.g. once its world UID is known).
                if (Files.notExists(file) && Files.notExists(backup(file)) && Files.notExists(journal(file))) {
                    result.split = new SplitLockStore(root, result);
                    result.split.awaitingFirstWrite = true;
                    return result;
                }
                if (!Files.notExists(file) && !Files.isRegularFile(file))
                    throw new IOException("Cannot read legacy file " + file);
                LockStore legacy = new LockStore(file, writer, logger);
                if (legacy.recoveryRequired()) {
                    LockStore recovered = recoverTabs(legacy);
                    if (recovered == null) return legacy;
                    legacy = recovered;
                }
                Files.createDirectories(file.getParent());
                var snapshot = legacy.snapshot();
                publishDirectory(root, stage -> new SplitLockStore(stage, result).save(snapshot, null, false));
            }
            result.split = new SplitLockStore(root, result);
            result.split.finishTransaction();
            for (Path part : result.split.discover()) result.split.load(part);
        } catch (IOException | java.io.UncheckedIOException failure) {
            // Unknown coverage (e.g. an unreadable directory). Keep protection active.
            result.recoveryRequired = true;
            result.startupProblem = "Cannot open " + root + ". Restore directory access and restart: " + failure;
            if (logger != null) logger.severe(result.startupProblem);
        }
        return result;
    }

    private static LockStore recoverTabs(LockStore old) throws IOException {
        if (!Files.isRegularFile(old.file)) return null;
        String raw = Files.readString(old.file);
        // Only repair indentation; never discard a line or guess an owner.
        // Only stray scalar metadata after a record is unambiguous. Indented lock
        // fields, keys, lists or nested blocks require a reviewed legacy repair.
        var metadata = Pattern.compile("\\t+[a-zA-Z][\\w-]*: [\\w -]+");
        Set<String> fields = Set.of("locks", "buddies", "notices", "journal-sequence", "public-containers",
                "owner", "salt", "hash", "remember-minutes", "guests");
        boolean afterTab = false;
        for (String line : raw.lines().toList()) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            if (line.startsWith("\t")) {
                if (!metadata.matcher(line).matches() || fields.contains(line.stripLeading().split(":", 2)[0])) return null;
                afterTab = true;
            } else {
                if (afterTab && line.startsWith(" ")) return null;
                afterTab = false;
            }
        }
        String fixed = Pattern.compile("(?m)^\\t+").matcher(raw)
                .replaceAll(m -> "    ".repeat(m.group().length()));
        if (fixed.equals(raw)) return null;
        var yaml = new YamlConfiguration();
        try { yaml.loadFromString(fixed); }
        catch (InvalidConfigurationException invalid) { return null; }
        var candidate = new LockStore(old.file, old.files, old.logger, false);
        candidate.loadRecords(yaml);
        if (candidate.problem != null || candidate.size() == 0) return null;
        candidate.replayJournal();
        if (candidate.recoveryRequired()) return null;
        if (old.logger != null) old.logger.warning("Migrating tab-indented locks.yml. Original retained at " + old.file);
        return candidate;
    }

    Path region(String key) {
        String[] fields = key.split(":");
        UUID world = UUID.fromString(fields[0]);
        int x = Integer.parseInt(fields[1]) >> 9, z = Integer.parseInt(fields[3]) >> 9;
        return root.resolve(world.toString()).resolve("r." + x + "." + z + ".yml");
    }

    String label(Path part) { return root.relativize(part).toString().replace('\\', '/'); }

    private static Path backup(Path part) { return part.resolveSibling(part.getFileName() + ".last-good"); }
    private static Path journal(Path part) { return part.resolveSibling(part.getFileName() + ".journal"); }
    static Path repairPath(Path part) {
        return part.resolveSibling(part.getFileName().toString().replace(".yml", ".repaired.yml"));
    }

    private Set<Path> discover() throws IOException {
        if (!Files.isDirectory(root)) throw new IOException("Missing part directory " + root);
        Set<Path> parts = new TreeSet<>();
        parts.add(players);
        try (var worlds = Files.list(root)) {
            for (Path world : worlds.toList()) {
                try { UUID.fromString(world.getFileName().toString()); }
                catch (IllegalArgumentException otherFile) { continue; }
                try (var files = Files.list(world)) {
                    for (Path file : files.toList()) {
                        String name = file.getFileName().toString().replaceFirst("\\.(last-good|journal|known)$", "");
                        if (REGION.matcher(name).matches()) parts.add(world.resolve(name));
                    }
                }
            }
        }
        return parts;
    }

    private LockStore readPart(Path part, Path input) throws IOException {
        var reader = new LockStore(part, store.files, store.logger, false);
        var yaml = LockStore.readYaml(input);
        if (!label(part).equals(yaml.getString("storage-part")))
            throw new IOException("Wrong or missing storage-part in " + input);
        reader.loadRecords(yaml);
        if (reader.problem != null) throw new IOException(reader.problem);
        validate(part, reader.snapshot());
        return reader;
    }

    private void load(Path part) throws IOException {
        var reader = new LockStore(part, store.files, store.logger, false);
        boolean fromCopy = false;
        boolean journalOnly = !part.equals(players) && Files.notExists(part) && Files.notExists(backup(part))
                && Files.notExists(known(part));
        if (!journalOnly) {
            try { reader = readPart(part, part); }
            catch (IOException bad) {
                try { reader = readPart(part, backup(part)); }
                catch (IOException unavailable) { damage(part, bad); return; }
                fromCopy = true;
                preserve.add(part);
                if (store.logger != null) store.logger.warning("Using " + backup(part) + " after " + bad);
            }
        }
        if (!Files.notExists(journal(part)) && !Files.isDirectory(journal(part))) {
            damage(part, new IOException("Cannot read journal directory " + journal(part)));
            return;
        }
        if (!fromCopy) saved.put(part, content(reader.snapshot()));
        reader.replayJournal();
        store.sequence = Math.max(store.sequence, reader.sequence);
        if (reader.recoveryRequired()) { damage(part, new IOException("Unreadable journal")); return; }
        var records = reader.snapshot();
        try { validate(part, records); }
        catch (IOException invalid) { damage(part, invalid); return; }
        store.merge(records);
        if (reader.pending() || fromCopy) {
            journaled.put(part, reader.sequence);
            store.dirty.set(true);
        }
    }

    private void damage(Path part, IOException why) {
        // A reviewed replacement must supersede every pre-existing journal entry.
        if (Files.isDirectory(journal(part))) try (var entries = Files.list(journal(part))) {
            for (Path entry : entries.toList()) {
                String name = entry.getFileName().toString();
                if (name.matches("[0-9]{20}\\.entry")) {
                    try { store.sequence = Math.max(store.sequence, Long.parseLong(name.substring(0, 20))); }
                    catch (NumberFormatException ignored) { /* not a producible sequence */ }
                }
            }
        } catch (IOException | java.io.UncheckedIOException unavailable) { why.addSuppressed(unavailable); }
        damaged.add(part);
        if (store.logger != null) store.logger.severe(instructions(part) + " (" + why + ")");
    }

    private String instructions(Path part) {
        return part + " requires repair. Supply " + repairPath(part) + " and run /vlockadmin restore.";
    }
    boolean hasDamage() { return !damaged.isEmpty(); }
    boolean blocked(String key) { return hasDamage() && damaged.contains(region(key)); }
    void check(Path part) throws IOException {
        if (damaged.contains(part)) throw new IOException(instructions(part));
        initializeForWrite();
    }

    private synchronized void initializeForWrite() throws IOException {
        if (!awaitingFirstWrite) return;
        Files.createDirectories(root.getParent());
        publishDirectory(root, stage -> new SplitLockStore(stage, store).save(empty(), null, false));
        awaitingFirstWrite = false;
    }
    String status() {
        return hasDamage() ? String.join(" ", damaged.stream().sorted().map(this::instructions).toList()) : pendingProblem;
    }
    boolean pendingTransaction() { return pendingProblem != null; }
    Path partToRepair() throws IOException {
        if (!hasDamage()) return null;
        var ready = damaged.stream().filter(p -> Files.isRegularFile(repairPath(p))).toList();
        if (ready.size() != 1) throw new IOException("Prepare one repaired part at a time. " + status());
        return ready.get(0);
    }

    void validate(Path part, LockStore.Snapshot s) throws IOException {
        if ((!s.buddies().isEmpty() || !s.notices().isEmpty()) && !part.equals(players))
            throw new IOException("Player records in " + part);
        for (String key : s.locks().keySet()) if (!LockStore.validKey(key) || !part.equals(region(key))) throw new IOException("Misplaced lock " + key);
        for (String key : s.reserved()) if (!LockStore.validKey(key) || !part.equals(region(key))) throw new IOException("Misplaced public site " + key);
    }

    private static LockStore.Snapshot empty() {
        return new LockStore.Snapshot(0, new HashMap<>(), Map.of(), Map.of(), new HashSet<>());
    }
    private static LockStore.Snapshot content(LockStore.Snapshot s) {
        return new LockStore.Snapshot(0, s.locks(), s.buddies(), s.notices(), s.reserved());
    }
    private Map<Path, LockStore.Snapshot> group(LockStore.Snapshot all) {
        Map<Path, LockStore.Snapshot> groups = new HashMap<>();
        groups.put(players, new LockStore.Snapshot(0, Map.of(), all.buddies(), all.notices(), Set.of()));
        all.locks().forEach((key, lock) -> groups.computeIfAbsent(region(key), p -> empty()).locks().put(key, lock));
        for (String key : all.reserved()) groups.computeIfAbsent(region(key), p -> empty()).reserved().add(key);
        return groups;
    }

    LockStore.Snapshot extract(Path part, LockStore.Snapshot all) { return group(all).getOrDefault(part, empty()); }

    void replacePart(LockStore.Snapshot all, Path part, LockStore.Snapshot replacement) {
        if (part.equals(players)) {
            all.buddies().clear();
            all.buddies().putAll(replacement.buddies());
            all.notices().clear();
            all.notices().putAll(replacement.notices());
        } else {
            all.locks().keySet().removeIf(k -> part.equals(region(k)));
            all.locks().putAll(replacement.locks());
            all.reserved().removeIf(k -> part.equals(region(k)));
            all.reserved().addAll(replacement.reserved());
        }
    }

    void journaled(Path part, long seq) { journaled.put(part, seq); }

    void save(LockStore.Snapshot all, Path repaired, boolean reviewed) throws IOException {
        initializeForWrite();
        finishTransaction();
        var groups = group(all);
        saved.keySet().forEach(p -> groups.computeIfAbsent(p, ignored -> empty()));
        journaled.keySet().forEach(p -> groups.computeIfAbsent(p, ignored -> empty()));
        if (repaired != null) groups.putIfAbsent(repaired, empty());
        Map<Path, YamlConfiguration> changes = new LinkedHashMap<>();
        for (var entry : groups.entrySet()) {
            Path part = entry.getKey();
            if (damaged.contains(part) && !part.equals(repaired)) continue;
            var data = entry.getValue();
            if (!part.equals(repaired) && data.equals(saved.get(part)) && !journaled.containsKey(part)) continue;
            var yaml = LockStore.yaml(data);
            yaml.set("journal-sequence", all.sequence());
            yaml.set("storage-part", label(part));
            changes.put(part, yaml);
        }
        if (reviewed && !changes.isEmpty()) {
            // Publish the entire reviewed edit (possibly across regions) before applying individual files.
            publishDirectory(root.resolve(".pending"), stage -> {
                for (var entry : changes.entrySet()) {
                    Path target = stage.resolve(root.relativize(entry.getKey()));
                    Files.createDirectories(target.getParent());
                    LockStore.saveYaml(target, entry.getValue());
                }
                if (repaired != null) Files.writeString(stage.resolve("repair"), label(repaired));
            });
            // Once published, the edit is durable. Restart or the next save completes installation.
            try { finishTransaction(); }
            catch (IOException retry) {
                pendingProblem = "Cannot finish lock transaction: " + retry;
                if (store.logger != null) store.logger.warning("Pending lock transaction: " + retry);
            }
        } else {
            IOException failed = null;
            for (var entry : changes.entrySet()) {
                try { install(entry.getKey(), entry.getValue(), false); }
                catch (IOException e) { failed = new IOException("Cannot save " + entry.getKey() + ": " + e.getMessage(), e); }
            }
            if (failed != null) throw failed;
        }
        if (repaired != null) damaged.remove(repaired);
        for (Path part : changes.keySet()) {
            saved.put(part, groups.get(part));
            journaled.computeIfPresent(part, (p, seq) -> seq <= all.sequence() ? null : seq);
        }
    }

    private interface DirectoryWriter { void write(Path directory) throws IOException; }

    private static void publishDirectory(Path destination, DirectoryWriter writer) throws IOException {
        Path stage = Files.createTempDirectory(destination.getParent(), ".lock-stage-");
        try {
            writer.write(stage);
            Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            try {
                List<Path> created;
                try (var paths = Files.walk(stage)) { created = paths.sorted(Comparator.reverseOrder()).toList(); }
                for (Path path : created) Files.deleteIfExists(path);
            } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void finishTransaction() throws IOException {
        Path pending = root.resolve(".pending");
        if (Files.notExists(pending)) { pendingProblem = null; return; }
        List<Path> entries;
        try (var paths = Files.walk(pending)) {
            entries = paths.sorted(Comparator.reverseOrder()).toList();
        }
        Path marker = pending.resolve("repair");
        Path repaired = Files.isRegularFile(marker) ? root.resolve(Files.readString(marker)) : null;
        for (Path path : entries) if (path.toString().endsWith(".yml")) {
            Path part = root.resolve(pending.relativize(path));
            install(part, LockStore.readYaml(path), part.equals(repaired));
        }
        // Rename before cleanup so interrupted cleanup cannot publish a partial transaction.
        Path done = root.resolve(".done-" + UUID.randomUUID());
        Files.move(pending, done, StandardCopyOption.ATOMIC_MOVE);
        pendingProblem = null;
        for (Path path : entries) Files.deleteIfExists(done.resolve(pending.relativize(path)));
    }

    private static Path known(Path part) { return part.resolveSibling(part.getFileName() + ".known"); }

    private void install(Path part, YamlConfiguration yaml, boolean repairing) throws IOException {
        Files.createDirectories(part.getParent());
        if ((repairing || preserve.contains(part)) && Files.isRegularFile(part)) YamlCheck.backup(part.toFile(), store.logger);
        store.files.write(part, yaml);
        try (var channel = java.nio.channels.FileChannel.open(part, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        LockStore.saveYaml(backup(part), yaml);
        if (Files.notExists(known(part))) Files.createFile(known(part));
        preserve.remove(part);
        if (repairing && Files.isRegularFile(journal(part))) {
            Files.move(journal(part), part.resolveSibling(part.getFileName() + ".journal.broken-" + UUID.randomUUID()));
        } else if (repairing && Files.isDirectory(journal(part))) {
            // Preserve evidence; later entries may already have arrived after the transaction committed.
            Path archive = part.resolveSibling(part.getFileName() + ".journal.broken-" + UUID.randomUUID());
            Files.createDirectory(archive);
            try (var entries = Files.list(journal(part))) {
                for (Path path : entries.filter(p -> p.toString().endsWith(".entry")).toList()) {
                    String name = path.getFileName().toString();
                    if (!name.matches("[0-9]{20}\\.entry") || name.compareTo(String.format(Locale.ROOT, "%020d.entry", yaml.getLong("journal-sequence"))) <= 0)
                        Files.move(path, archive.resolve(path.getFileName()));
                }
            }
        } else LockStore.retireJournal(journal(part), yaml.getLong("journal-sequence"));
    }
}
