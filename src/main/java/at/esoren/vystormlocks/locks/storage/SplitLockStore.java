package at.esoren.vystormlocks.locks.storage;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Routes snapshots and journals by 512-block region. Setup runs on the server thread only, serialized writes on any thread. */
final class SplitLockStore {
    private static final Pattern REGION = Pattern.compile("r\\.-?\\d+\\.-?\\d+\\.yml");
    private final LockStore store;
    private final Path root;
    final Path players;
    private boolean awaitingFirstWrite;
    private volatile String pendingProblem;
    /** A published reviewed edit whose parts the writer still installs (1.8.2). */
    private volatile boolean installing;
    private static final String TRANSACTION = "transaction.yml";
    private final Set<Path> preserve = new HashSet<>();
    private final Set<Path> damaged = ConcurrentHashMap.newKeySet();
    private final Map<Path, LockStore.Snapshot> saved = new HashMap<>();
    private final Map<Path, Long> journaled = new ConcurrentHashMap<>();

    SplitLockStore(Path root, LockStore store, boolean awaitingFirstWrite) {
        this.awaitingFirstWrite = awaitingFirstWrite;
        this.root = root;
        this.store = store;
        players = root.resolve("players.yml");
    }

    void loadAll() throws IOException {
        finishTransaction();
        for (Path part : discover()) load(part);
    }

    Path region(String key) {
        String[] fields = key.split(":");
        UUID world = UUID.fromString(fields[0]);
        int x = Integer.parseInt(fields[1]) >> 9, z = Integer.parseInt(fields[3]) >> 9;
        return root.resolve(world.toString()).resolve("r." + x + "." + z + ".yml");
    }

    String label(Path part) { return root.relativize(part).toString().replace('\\', '/'); }

    static Path backup(Path part) { return part.resolveSibling(part.getFileName() + ".last-good"); }
    static Path journal(Path part) { return part.resolveSibling(part.getFileName() + ".journal"); }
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
        var reader = new LockStore(part, store.files, store.logger, store.yaml, false);
        var yaml = LockYaml.readYaml(store.yaml, input);
        if (!label(part).equals(yaml.getString("storage-part")))
            throw new IOException("Wrong or missing storage-part in " + input);
        LockYaml.loadRecords(reader, yaml);
        if (reader.problem != null) throw new IOException(reader.problem);
        validate(part, reader.snapshot());
        return reader;
    }

    private void load(Path part) throws IOException {
        var reader = new LockStore(part, store.files, store.logger, store.yaml, false);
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
                if (store.logger != null) store.logger.warning(part + " is unreadable (" + bad.getMessage() + "). Loaded its last good copy "
                        + backup(part).getFileName() + " instead: the locks of " + area(part) + " work normally and the part is written again on the next save.");
            }
        }
        if (!Files.notExists(journal(part)) && !Files.isDirectory(journal(part))) {
            damage(part, new IOException("Cannot read journal directory " + journal(part)));
            return;
        }
        if (!fromCopy) saved.put(part, content(reader.snapshot()));
        LockJournal.replayJournal(reader);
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
        if (store.logger != null) store.logger.severe("Cannot load " + part + " or its last good copy (" + why.getMessage() + "). Containers in "
                + area(part) + " stay locked for everyone until it is repaired; all other locks work normally. " + instructions(part));
    }

    /** The blocks a part covers, for log messages. */
    String area(Path part) {
        if (part.equals(players)) return "no area (buddy lists only)";
        var m = java.util.regex.Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.yml").matcher(part.getFileName().toString());
        if (!m.matches()) return label(part);
        int x = Integer.parseInt(m.group(1)) << 9, z = Integer.parseInt(m.group(2)) << 9;
        return "world " + part.getParent().getFileName() + " x " + x + ".." + (x + 511) + " z " + z + ".." + (z + 511);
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
        publishDirectory(root, stage -> new SplitLockStore(stage, store, false).save(empty(), null, false));
        awaitingFirstWrite = false;
    }
    String status() {
        return hasDamage() ? String.join(" ", damaged.stream().sorted().map(this::instructions).toList()) : pendingProblem;
    }
    boolean pendingTransaction() { return pendingProblem != null || installing; }
    Path partToRepair() throws IOException {
        if (!hasDamage()) return null;
        var ready = damaged.stream().filter(p -> Files.isRegularFile(repairPath(p))).toList();
        if (ready.size() != 1) throw new IOException("Prepare one repaired part at a time. " + status());
        return ready.get(0);
    }

    void validate(Path part, LockStore.Snapshot s) throws IOException {
        if ((!s.buddies().isEmpty() || !s.notices().isEmpty()) && !part.equals(players))
            throw new IOException("Player records in " + part);
        for (String key : s.locks().keySet()) if (!LockYaml.validKey(key) || !part.equals(region(key))) throw new IOException("Misplaced lock " + key);
        for (String key : s.reserved()) if (!LockYaml.validKey(key) || !part.equals(region(key))) throw new IOException("Misplaced public site " + key);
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
        // A reviewed edit on the server thread only queues its transaction; the writer installs earlier ones.
        if (!(reviewed && store.deferred())) finishTransaction();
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
            var yaml = LockYaml.yaml(data);
            yaml.set("journal-sequence", all.sequence());
            yaml.set("storage-part", label(part));
            changes.put(part, yaml);
        }
        if (reviewed && !changes.isEmpty()) {
            // Publish the entire reviewed edit (possibly across regions) before applying individual files.
            // One synced file, not one per part: a transfer over hundreds of regions froze the server thread
            // for more than 35 seconds with four synced files per region (T-204).
            var transaction = new YamlConfiguration();
            List<Map<String, String>> parts = new ArrayList<>();
            for (var entry : changes.entrySet())
                parts.add(Map.of("part", label(entry.getKey()), "data", entry.getValue().saveToString()));
            transaction.set("parts", parts);
            if (repaired != null) transaction.set("repair", label(repaired));
            // Queued by sequence: a second edit can be published while the writer still installs the first.
            publishDirectory(root.resolve(String.format(Locale.ROOT, ".pending-%020d", all.sequence())),
                    stage -> LockYaml.saveYaml(stage.resolve(TRANSACTION), transaction));
            // Once published, the edit is durable. The writer, a restart or the next save installs the parts.
            if (store.deferred()) installing = true;
            else try { finishTransaction(); }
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

    /** Populates a staged directory on any thread. */
    interface DirectoryWriter { void write(Path directory) throws IOException; }

    static void publishDirectory(Path destination, DirectoryWriter writer) throws IOException {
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

    /** A published transaction being installed part by part. */
    /** Tracks transaction installation on any thread under the writing lock. */
    private record Step(Path dir, List<Map.Entry<Path, YamlConfiguration>> parts, Path repaired, int[] next) {}
    private Step step;

    /** Published transactions, oldest first: the 1.7.2-1.8.1 ".pending" folder, then ".pending-<sequence>". */
    private List<Path> queued() throws IOException {
        List<Path> queue = new ArrayList<>();
        if (!Files.isDirectory(root)) return queue;
        if (Files.isDirectory(root.resolve(".pending"))) queue.add(root.resolve(".pending"));
        try (var entries = Files.list(root)) {
            entries.filter(p -> p.getFileName().toString().matches("\\.pending-[0-9]{20}") && Files.isDirectory(p))
                    .sorted().forEach(queue::add);
        }
        return queue;
    }

    private Step loadTransaction(Path pending) throws IOException {
        List<Map.Entry<Path, YamlConfiguration>> parts = new ArrayList<>();
        Path transaction = pending.resolve(TRANSACTION);
        Path repaired;
        if (Files.isRegularFile(transaction)) {
            var yaml = LockYaml.readYaml(store.yaml, transaction);
            repaired = yaml.isString("repair") ? part(yaml.getString("repair")) : null;
            for (Map<?, ?> entry : yaml.getMapList("parts")) {
                if (!(entry.get("part") instanceof String label) || !(entry.get("data") instanceof String data))
                    throw new IOException("Damaged lock transaction " + transaction);
                var content = new YamlConfiguration();
                try { content.loadFromString(data); }
                catch (InvalidConfigurationException invalid) { throw new IOException("Damaged lock transaction " + transaction, invalid); }
                parts.add(Map.entry(part(label), content));
            }
        } else {
            // Layout of 1.7.2 to 1.8.1: one staged file per part.
            Path marker = pending.resolve("repair");
            repaired = Files.isRegularFile(marker) ? root.resolve(Files.readString(marker)) : null;
            List<Path> files;
            try (var paths = Files.walk(pending)) { files = paths.filter(p -> p.toString().endsWith(".yml")).sorted().toList(); }
            for (Path path : files) parts.add(Map.entry(root.resolve(pending.relativize(path)), LockYaml.readYaml(store.yaml, path)));
        }
        return new Step(pending, parts, repaired, new int[1]);
    }

    /**
     * Installs the next part of the oldest published transaction (callers hold the store's write lock, so the
     * server thread waits for one part at most). Returns false when nothing is left.
     */
    boolean installStep() throws IOException {
        if (step == null) {
            var queue = queued();
            if (queue.isEmpty()) { pendingProblem = null; installing = false; return false; }
            step = loadTransaction(queue.get(0));
        }
        if (step.next()[0] < step.parts().size()) {
            var entry = step.parts().get(step.next()[0]);
            install(entry.getKey(), entry.getValue(), entry.getKey().equals(step.repaired()));
            step.next()[0]++;
            return true;
        }
        Path pending = step.dir();
        step = null;
        List<Path> entries;
        try (var paths = Files.walk(pending)) { entries = paths.sorted(Comparator.reverseOrder()).toList(); }
        // Rename before cleanup so interrupted cleanup cannot publish a partial transaction.
        Path done = root.resolve(".done-" + UUID.randomUUID());
        Files.move(pending, done, StandardCopyOption.ATOMIC_MOVE);
        for (Path path : entries) Files.deleteIfExists(done.resolve(pending.relativize(path)));
        return true;
    }

    private void finishTransaction() throws IOException {
        try { while (installStep()) { /* all queued transactions, in order */ } }
        catch (IOException failed) { step = null; throw failed; }
    }

    private Path part(String label) throws IOException {
        Path part = root.resolve(label).normalize();
        if (!part.startsWith(root.normalize()) || !(part.equals(players) || REGION.matcher(part.getFileName().toString()).matches()))
            throw new IOException("Invalid part in lock transaction: " + label);
        return part;
    }

    private static Path known(Path part) { return part.resolveSibling(part.getFileName() + ".known"); }

    private void install(Path part, YamlConfiguration yaml, boolean repairing) throws IOException {
        Files.createDirectories(part.getParent());
        if ((repairing || preserve.contains(part)) && Files.isRegularFile(part)) LockYaml.copyAside(part.toFile(), store.logger);
        store.files.write(part, yaml);
        try (var channel = java.nio.channels.FileChannel.open(part, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        LockYaml.saveYaml(backup(part), yaml);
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
        } else LockJournal.retireJournal(journal(part), yaml.getLong("journal-sequence"));
    }
}
