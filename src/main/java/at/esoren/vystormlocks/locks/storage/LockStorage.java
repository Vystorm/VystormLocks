package at.esoren.vystormlocks.locks.storage;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Opens regional storage and migrates legacy snapshots on the server thread only.
 * Internal, not API.
 */
public final class LockStorage {
    private LockStorage() {}

    /** @param yaml Core's YAML part, {@code api.data().yaml()} */
    public static LockStore open(Path file, LockStore.Writer writer, Logger logger, Vystorm.vystorm_core.config.YamlFilesInterface yaml) {
        LockStore result = new LockStore(file, writer, logger, yaml, false);
        Path root = file.resolveSibling("parts");
        try {
            sweep(file.getParent(), root, logger);
            if (Files.notExists(root)) {
                // Publishing parts commits the migration. An unused server may still receive
                // its legacy files offline after its first boot (e.g. once its world UID is known).
                if (Files.notExists(file) && Files.notExists(SplitLockStore.backup(file)) && Files.notExists(SplitLockStore.journal(file))) {
                    result.split = new SplitLockStore(root, result, true);
                    return result;
                }
                if (!Files.notExists(file) && !Files.isRegularFile(file))
                    throw new IOException("Cannot read legacy file " + file);
                LockStore legacy = new LockStore(file, writer, logger, yaml);
                if (legacy.recoveryRequired()) {
                    LockStore recovered = recoverTabs(legacy);
                    if (recovered == null) return legacy;
                    legacy = recovered;
                }
                Files.createDirectories(file.getParent());
                var snapshot = legacy.snapshot();
                SplitLockStore.publishDirectory(root, stage -> new SplitLockStore(stage, result, false).save(snapshot, null, false));
            }
            result.split = new SplitLockStore(root, result, false);
            result.split.loadAll();
        } catch (IOException | java.io.UncheckedIOException failure) {
            // Unknown coverage (e.g. an unreadable directory). Keep protection active.
            result.recoveryRequired = true;
            result.startupProblem = "Cannot open " + root + ". Restore directory access and restart: " + failure;
            if (logger != null) logger.severe(result.startupProblem);
        }
        return result;
    }

    /**
     * Removes what a server stop in the middle of a write leaves behind: unpublished stage folders (a migration or an
     * edit that never became visible), finished transactions and temporary files. None of them is ever read.
     */
    static void sweep(Path folder, Path root, Logger logger) {
        List<Path> leftovers = new ArrayList<>();
        for (Path dir : List.of(folder, root)) {
            if (dir == null || !Files.isDirectory(dir)) continue;
            try (var entries = Files.list(dir)) {
                for (Path p : entries.toList()) {
                    String name = p.getFileName().toString();
                    if (Files.isDirectory(p) && (name.startsWith(".lock-stage-") || dir == root && name.startsWith(".done-"))) leftovers.add(p);
                    else if (dir == root && Files.isDirectory(p)) try (var files = Files.list(p)) {
                        files.filter(t -> t.getFileName().toString().endsWith(".tmp") && Files.isRegularFile(t)).forEach(leftovers::add);
                    }
                }
            } catch (IOException | java.io.UncheckedIOException unreadable) { return; }
        }
        int removed = 0;
        for (Path leftover : leftovers) {
            try (var paths = Files.walk(leftover)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
                removed++;
            } catch (IOException | java.io.UncheckedIOException busy) { /* tried again on the next start */ }
        }
        if (removed > 0 && logger != null) logger.info("Removed " + removed + " unfinished lock file(s) left by an earlier server stop.");
    }

    private static LockStore recoverTabs(LockStore old) throws IOException {
        if (!Files.isRegularFile(old.file)) return null;
        String raw = Files.readString(old.file);
        // Only repair indentation; never discard a line or guess an owner.
        // Only stray scalar metadata after a record is unambiguous. Indented lock
        // fields, keys, lists or nested blocks require a reviewed legacy repair.
        var metadata = Pattern.compile("\\t+[a-zA-Z][\\w-]*: [\\w -]+");
        Set<String> fields = Set.of("locks", "buddies", "notices", "journal-sequence", "public-containers",
                "owner", "salt", "hash", "remember-minutes", "guests", "access");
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
        var candidate = new LockStore(old.file, old.files, old.logger, old.yaml, false);
        LockYaml.loadRecords(candidate, yaml);
        if (candidate.problem != null || candidate.size() == 0) return null;
        LockJournal.replayJournal(candidate);
        if (candidate.recoveryRequired()) return null;
        if (old.logger != null) old.logger.warning("Migrating tab-indented locks.yml. Original retained at " + old.file);
        return candidate;
    }
}
