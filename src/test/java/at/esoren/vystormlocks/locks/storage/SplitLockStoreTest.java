package at.esoren.vystormlocks.locks.storage;

import at.esoren.vystormlocks.locks.internal.Lock;

import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises split lock store on any thread with isolated fixtures. */
class SplitLockStoreTest {
    @TempDir Path dir;
    final UUID world = UUID.randomUUID(), owner = UUID.randomUUID(), buddy = UUID.randomUUID();
    final String west = LockStore.key(world, -1, 64, 0), east = LockStore.key(world, 0, 64, 0);
    Path legacy() { return dir.resolve("locks.yml"); }
    Path westFile() { return dir.resolve("parts/" + world + "/r.-1.0.yml"); }
    LockStore open() { return LockStorage.open(legacy(), LockYaml::saveYaml, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT); }
    java.util.List<Path> queued() throws IOException {
        if (!Files.isDirectory(dir.resolve("parts"))) return java.util.List.of();
        try (var files = Files.list(dir.resolve("parts"))) {
            return files.filter(p -> p.getFileName().toString().startsWith(".pending")).sorted().toList();
        }
    }

    @Test void firstJournaledLockCommitsSplitStorageBeforeTheFirstSnapshot() throws Exception {
        var store = open().deferWrites(task -> {});
        store.put(west, new Lock(owner, null, null));
        assertFalse(Files.exists(westFile()));
        new LockStore(legacy(), LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).put(east, new Lock(buddy, null, null));

        var restarted = open();
        assertFalse(restarted.recoveryRequired());
        assertEquals(owner, restarted.get(west).orElseThrow().owner());
        assertTrue(restarted.get(east).isEmpty());
    }

    @Test void migrateSnapshotAndPendingJournalOnce() throws Exception {
        var old = new LockStore(legacy(), LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        old.put(west, new Lock(owner, null, null).withPassword("secret"));
        byte[] original = Files.readAllBytes(legacy());
        old.deferWrites(task -> {});
        old.addBuddy(owner, buddy);
        var split = open();
        assertTrue(split.get(west).orElseThrow().matches("secret"));
        assertTrue(split.notices(buddy).contains(owner));
        assertTrue(Files.isRegularFile(dir.resolve("parts/players.yml")));
        split.remove(west);
        assertTrue(open().get(west).isEmpty());
        assertArrayEquals(original, Files.readAllBytes(legacy()));
    }

    @Test void migrationFailureLeavesOriginalAndRetriesOnRestart() throws Exception {
        new LockStore(legacy(), LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).put(west, new Lock(owner, null, null));
        byte[] before = Files.readAllBytes(legacy());
        var failed = LockStorage.open(legacy(), (path, yaml) -> { throw new IOException("disk full"); }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertTrue(failed.recoveryRequired(east));
        assertArrayEquals(before, Files.readAllBytes(legacy()));
        assertFalse(Files.exists(dir.resolve("parts")));
        try (var files = Files.list(dir)) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().startsWith(".lock-stage-")));
        }
        assertEquals(owner, open().get(west).orElseThrow().owner());
    }

    @Test void damagedRegionUsesCopyOrIsolatesAndRestoresOnlyThatRegion() throws Exception {
        var store = open();
        store.put(west, new Lock(owner, null, null));
        store.put(east, new Lock(buddy, null, null));
        Path copy = Path.of(westFile() + ".last-good");
        Files.writeString(westFile(), "[");
        assertEquals(owner, open().get(west).orElseThrow().owner());
        Files.move(copy, westFile().resolveSibling("r.-1.0.repaired.yml"));
        store = open();
        assertTrue(store.recoveryRequired(west));
        assertFalse(store.recoveryRequired(east));
        assertFalse(store.recoveryRequired(LockStore.key(UUID.randomUUID(), -1, 64, 0)));
        assertTrue(store.saveProblem().contains("r.-1.0.repaired.yml"));
        store.addBuddy(owner, buddy);
        store.restore(store.readRepair());
        store = open();
        assertFalse(store.recoveryRequired(west));
        assertEquals(owner, store.get(west).orElseThrow().owner());
        assertEquals(buddy, store.get(east).orElseThrow().owner());
        assertTrue(store.isBuddy(owner, buddy));
    }

    @Test void logNamesTheDamagedAreaAndSaysTheRestWorks() throws Exception {
        open().put(west, new Lock(owner, null, null));
        var lines = new java.util.ArrayList<String>();
        var logger = java.util.logging.Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) { lines.add(record.getMessage()); }
            @Override public void flush() {}
            @Override public void close() {}
        });
        Files.writeString(westFile(), "[");
        LockStorage.open(legacy(), LockYaml::saveYaml, logger, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertTrue(lines.stream().anyMatch(l -> l.contains("last good copy") && l.contains("x -512..-1 z 0..511")), lines.toString());
        lines.clear();
        Files.writeString(Path.of(westFile() + ".last-good"), "[");
        LockStorage.open(legacy(), LockYaml::saveYaml, logger, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertTrue(lines.stream().anyMatch(l -> l.contains("x -512..-1 z 0..511") && l.contains("all other locks work normally")
                && l.contains("r.-1.0.repaired.yml")), lines.toString());
    }

    @Test void failedSnapshotKeepsPreviousFileAndJournal() throws Exception {
        open().put(west, new Lock(owner, null, null));
        byte[] previous = Files.readAllBytes(westFile());
        var store = LockStorage.open(legacy(), (path, yaml) -> { throw new IOException("disk full"); }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT)
                .deferWrites(Runnable::run);
        store.put(west, new Lock(buddy, null, null));
        store.flush();
        assertArrayEquals(previous, Files.readAllBytes(westFile()));
        assertEquals(buddy, open().get(west).orElseThrow().owner());
    }

    @Test void serializationFailureKeepsOldPartAndRemovesItsTemporaryFile() throws Exception {
        open().put(west, new Lock(owner, null, null));
        Path part = westFile();
        byte[] before = Files.readAllBytes(part);
        var broken = new org.bukkit.configuration.file.YamlConfiguration() {
            @Override public void save(java.io.File temp) throws IOException {
                Files.writeString(temp.toPath(), "half-written snapshot");
                throw new IOException("injected partial write");
            }
        };
        assertThrows(IOException.class, () -> LockYaml.saveYaml(part, broken));
        assertArrayEquals(before, Files.readAllBytes(part));
        try (var siblings = Files.list(part.getParent())) {
            assertFalse(siblings.anyMatch(p -> p.toString().endsWith(".tmp")));
        }
    }

    @Test void tabDamagedLegacyLockSurvivesAlongsideNewLockAndFreeControl() throws Exception {
        String input = "locks:\n  " + west.replace(':', '|') + ":\n    owner: " + owner
                + "\n\tproof-broken: tab-indented line\nbuddies: {}\n";
        Files.writeString(legacy(), input);
        var store = open();
        store.put(east, new Lock(buddy, null, null));
        assertEquals(owner, store.get(west).orElseThrow().owner());
        String control = LockStore.key(world, 1, 64, 0);
        assertFalse(store.recoveryRequired(control));
        assertTrue(store.get(control).isEmpty());
        assertEquals(input, Files.readString(legacy()));
    }

    @Test void playerRecoveryLeavesContainersUsableAndRestoreKeepsRegionEdits() throws Exception {
        var store = open();
        store.addBuddy(owner, buddy);
        Path players = dir.resolve("parts/players.yml");
        Files.move(Path.of(players + ".last-good"), players.resolveSibling("players.repaired.yml"));
        Files.writeString(players, "broken: [");
        var damaged = open();
        assertFalse(damaged.isBuddy(owner, buddy));
        assertThrows(IOException.class, () -> damaged.addBuddy(owner, buddy));
        assertFalse(damaged.recoveryRequired(east));
        damaged.put(east, new Lock(owner, null, null));
        damaged.restore(damaged.readRepair());
        assertTrue(open().isBuddy(owner, buddy));
        assertEquals(owner, open().get(east).orElseThrow().owner());
    }

    @Test void journalDamageAndMissingKnownRegionAreLocal() throws Exception {
        var store = open();
        store.put(west, new Lock(owner, null, null));
        Path part = westFile();
        Path journal = Path.of(part + ".journal");
        Files.write(journal.resolve("00000000000000000088.entry"), new byte[]{1});
        var damaged = open();
        assertTrue(damaged.recoveryRequired(west));
        damaged.put(east, new Lock(buddy, null, null));
        Files.copy(part, part.resolveSibling("r.-1.0.repaired.yml"));
        damaged.restore(damaged.readRepair());
        assertFalse(open().recoveryRequired(west));

        Files.delete(part);
        Files.delete(Path.of(part + ".last-good"));
        damaged = open();
        assertTrue(damaged.recoveryRequired(west));
        assertFalse(damaged.recoveryRequired(east));
        assertEquals(buddy, damaged.get(east).orElseThrow().owner());
    }

    @Test void interruptedReviewedTransferFinishesAcrossRegionsOnRestart() throws Exception {
        var initial = open();
        initial.put(west, new Lock(owner, null, null));
        initial.put(east, new Lock(owner, null, null));
        var interrupted = LockStorage.open(legacy(), (path, yaml) -> {
            if (path.equals(westFile())) throw new IOException("injected write failure");
            LockYaml.saveYaml(path, yaml);
        }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        interrupted.transfer(java.util.Map.of(west, interrupted.get(west).orElseThrow(),
                east, interrupted.get(east).orElseThrow()), buddy);
        assertTrue(interrupted.pending());
        var reopened = open();
        assertEquals(buddy, reopened.get(west).orElseThrow().owner());
        assertEquals(buddy, reopened.get(east).orElseThrow().owner());
        assertEquals(java.util.List.of(), queued());
    }

    /**
     * T-204 server proof: a console transfer of 781 locks over about 380 regions froze the server thread for more than
     * 35 seconds (4 synced files per region), close to Paper's watchdog. The reviewed edit is now made durable as ONE
     * synced transaction file on the calling thread; the parts are installed by the writer.
     */
    @Test void reviewedEditAcrossManyRegionsWritesOneFileOnTheCallingThread() throws Exception {
        var seed = open();
        var selection = new java.util.HashMap<String, Lock>();
        for (int i = 0; i < 40; i++) seed.put(LockStore.key(world, i * 512, 64, 0), new Lock(owner, null, null));
        var writes = new java.util.ArrayList<Path>();
        var tasks = new java.util.ArrayList<Runnable>();
        var store = LockStorage.open(legacy(), (path, yaml) -> { writes.add(path); LockYaml.saveYaml(path, yaml); }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT)
                .deferWrites(tasks::add);
        for (String key : store.keys()) selection.put(key, store.get(key).orElseThrow());
        store.transfer(selection, buddy);

        assertEquals(java.util.List.of(), writes, "no part file is written on the calling thread");
        assertEquals(1, queued().size());
        try (var staged = Files.list(queued().get(0))) {
            assertEquals(java.util.List.of("transaction.yml"), staged.map(p -> p.getFileName().toString()).toList());
        }
        assertEquals(buddy, store.get(LockStore.key(world, 512, 64, 0)).orElseThrow().owner());
        // a crash before the writer ran: the restart installs the transaction
        var crashed = open();
        for (String key : selection.keySet()) assertEquals(buddy, crashed.get(key).orElseThrow().owner());
        assertEquals(java.util.List.of(), queued());
    }

    /** Server proof: a restore right after a big transfer installed the transfer on the server thread (watchdog dumps). */
    LockStore twoQueuedEdits(java.util.List<Path> writes, java.util.List<Runnable> tasks, UUID third) throws Exception {
        var seed = open();
        for (int i = 0; i < 20; i++) seed.put(LockStore.key(world, i * 512, 64, 0), new Lock(owner, null, null));
        var store = LockStorage.open(legacy(), (path, yaml) -> { writes.add(path); LockYaml.saveYaml(path, yaml); }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT)
                .deferWrites(tasks::add);
        for (UUID next : java.util.List.of(buddy, third)) {
            var selection = new java.util.HashMap<String, Lock>();
            for (String key : store.keys()) selection.put(key, store.get(key).orElseThrow());
            store.transfer(selection, next);
        }
        return store;
    }

    @Test void secondReviewedEditQueuesBehindTheFirstAndARestartInstallsBothInOrder() throws Exception {
        var writes = new java.util.ArrayList<Path>();
        UUID third = UUID.randomUUID();
        twoQueuedEdits(writes, new java.util.ArrayList<>(), third);
        assertEquals(java.util.List.of(), writes, "nothing installed on the calling thread");
        assertEquals(2, queued().size());
        var restarted = open();
        assertEquals(20, restarted.size());
        for (String key : restarted.keys()) assertEquals(third, restarted.get(key).orElseThrow().owner());
        assertEquals(java.util.List.of(), queued());
    }

    @Test void writerInstallsQueuedEditsInOrder() throws Exception {
        var writes = new java.util.ArrayList<Path>();
        var tasks = new java.util.ArrayList<Runnable>();
        UUID third = UUID.randomUUID();
        var store = twoQueuedEdits(writes, tasks, third);
        store.flush();
        tasks.forEach(Runnable::run);
        assertEquals(java.util.List.of(), queued());
        assertEquals(40, writes.size(), "each of the 20 parts once per edit");
        assertFalse(store.pending());
        var reopened = open();
        for (String key : reopened.keys()) assertEquals(third, reopened.get(key).orElseThrow().owner());
    }

    @Test void writerInstallsAReviewedEditAndLaterChangesStayOnTop() throws Exception {
        var tasks = new java.util.ArrayList<Runnable>();
        var store = open().deferWrites(tasks::add);
        store.put(west, new Lock(owner, null, null));
        store.put(east, new Lock(owner, null, null));
        store.flush();
        tasks.forEach(Runnable::run);
        tasks.clear();
        store.transfer(java.util.Map.of(west, store.get(west).orElseThrow(), east, store.get(east).orElseThrow()), buddy);
        assertTrue(store.pending(), "the writer still has to install the parts");
        store.remove(east);
        store.flush();
        tasks.forEach(Runnable::run);
        assertEquals(java.util.List.of(), queued());
        assertTrue(LockYaml.readYaml(Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT, westFile()).getString("locks." + west.replace(':', '|') + ".owner").equals(buddy.toString()));
        var reopened = open();
        assertEquals(buddy, reopened.get(west).orElseThrow().owner());
        assertTrue(reopened.get(east).isEmpty());
    }

    @Test void transactionWrittenByTheOldPerFileLayoutStillFinishes() throws Exception {
        var store = open();
        store.put(west, new Lock(owner, null, null));
        // 1.8.1 staged one file per part under .pending
        var yaml = LockYaml.yaml(new LockStore.Snapshot(9, java.util.Map.of(west, new Lock(buddy, null, null)),
                java.util.Map.of(), java.util.Map.of(), java.util.Set.of()));
        yaml.set("storage-part", world + "/r.-1.0.yml");
        Path staged = dir.resolve("parts/.pending/" + world + "/r.-1.0.yml");
        Files.createDirectories(staged.getParent());
        LockYaml.saveYaml(staged, yaml);
        assertEquals(buddy, open().get(west).orElseThrow().owner());
        assertEquals(java.util.List.of(), queued());
    }

    @Test void leftoversOfAKilledServerAreRemovedAndMigrationRuns() throws Exception {
        new LockStore(legacy(), LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).put(west, new Lock(owner, null, null));
        // a migration killed half way: an unpublished stage folder next to locks.yml
        Path stage = dir.resolve(".lock-stage-123/" + world + "/r.-1.0.yml");
        Files.createDirectories(stage.getParent());
        Files.writeString(stage, "locks: {}");
        var store = open();
        assertEquals(owner, store.get(west).orElseThrow().owner());
        assertFalse(Files.exists(dir.resolve(".lock-stage-123")));
        // an edit killed half way, a finished transaction and an interrupted temporary file
        Files.createDirectories(dir.resolve("parts/.lock-stage-9/x"));
        Files.createDirectories(dir.resolve("parts/.done-1/" + world));
        Path tmp = westFile().resolveSibling("r.-1.0.yml.42.tmp");
        Files.writeString(tmp, "locks: [");
        assertEquals(owner, open().get(west).orElseThrow().owner());
        assertFalse(Files.exists(dir.resolve("parts/.lock-stage-9")));
        assertFalse(Files.exists(dir.resolve("parts/.done-1")));
        assertFalse(Files.exists(tmp));
        assertTrue(Files.exists(westFile()));
    }

    @Test void unrelatedRegionIsNeverWrittenForOneChange() throws Exception {
        var store = open();
        store.put(east, new Lock(owner, null, null));
        store.put(west, new Lock(buddy, null, null));
        var writes = new java.util.ArrayList<Path>();
        var loaded = LockStorage.open(legacy(), (path, yaml) -> {
            writes.add(path);
            LockYaml.saveYaml(path, yaml);
        }, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        loaded.remove(west);
        assertEquals(java.util.List.of(westFile()), writes);
    }
    /** Copies the journal entries of a part, as they were before a writer could retire them. */
    java.util.Map<Path, byte[]> entries(Path part) throws IOException {
        var copies = new java.util.LinkedHashMap<Path, byte[]>();
        Path journal = Path.of(part + ".journal");
        if (!Files.isDirectory(journal)) return copies;
        try (var files = Files.list(journal)) {
            for (Path entry : files.filter(f -> f.toString().endsWith(".entry")).sorted().toList()) copies.put(entry, Files.readAllBytes(entry));
        }
        return copies;
    }

    @Test void crashBeforeTheJournalWasRetiredNeverBringsBackARemovedBuddyOrLock() throws Exception {
        var tasks = new java.util.ArrayList<Runnable>();
        var store = open().deferWrites(tasks::add);
        store.put(west, new Lock(owner, null, null));
        store.addBuddy(owner, buddy);
        store.removeBuddy(owner, buddy);
        store.remove(west);
        var stale = new java.util.LinkedHashMap<Path, byte[]>(entries(dir.resolve("parts/players.yml")));
        stale.putAll(entries(westFile()));
        assertEquals(4, stale.size());
        store.flush();
        tasks.forEach(Runnable::run);
        // the server died after the snapshots were written, before the old entries were deleted
        for (var entry : stale.entrySet()) {
            Files.createDirectories(entry.getKey().getParent());
            Files.write(entry.getKey(), entry.getValue());
        }
        var restarted = open();
        assertFalse(restarted.recoveryRequired());
        assertFalse(restarted.isBuddy(owner, buddy), "a removed buddy must not get access back");
        assertTrue(restarted.get(west).isEmpty(), "a removed lock must not come back");
    }

    @Test void unreadablePartAfterACrashUsesTheLastGoodCopyPlusTheNewerJournal() throws Exception {
        open().put(west, new Lock(owner, null, null));
        var store = open().deferWrites(task -> {}); // the writer never ran: the change exists only in the journal
        store.put(west, new Lock(buddy, null, null));
        Files.writeString(westFile(), "locks: [");
        var restarted = open();
        assertFalse(restarted.recoveryRequired(west));
        assertEquals(buddy, restarted.get(west).orElseThrow().owner(), "the journaled change is replayed on the copy");
        restarted.put(east, new Lock(owner, null, null));
        assertEquals(buddy, open().get(west).orElseThrow().owner());
        assertEquals(owner, open().get(east).orElseThrow().owner());
    }

    @Test void entryCutOffBeforeItsRenameIsIgnoredAndTheRegionStaysUsable() throws Exception {
        var store = open();
        store.put(west, new Lock(owner, null, null));
        Path journal = Path.of(westFile() + ".journal");
        Files.createDirectories(journal);
        Files.write(journal.resolve("entry-4711.tmp"), new byte[] {0, 3, 'p', 'u'}); // half an entry
        var restarted = open();
        assertFalse(restarted.recoveryRequired(west));
        assertEquals(owner, restarted.get(west).orElseThrow().owner());
        restarted.put(west, new Lock(buddy, null, null));
        assertEquals(buddy, open().get(west).orElseThrow().owner());
    }

    @Test void damagedQueuedTransactionKeepsEveryContainerLockedAndKeepsTheEvidence() throws Exception {
        var store = open();
        store.put(west, new Lock(owner, null, null));
        byte[] part = Files.readAllBytes(westFile());
        Path pending = dir.resolve("parts/.pending-00000000000000000009");
        Files.createDirectories(pending);
        Files.writeString(pending.resolve("transaction.yml"), "parts:\n- part: 42\n");
        var damaged = open();
        assertTrue(damaged.recoveryRequired(west));
        assertTrue(damaged.recoveryRequired(east), "unknown state: nothing is opened for everyone");
        assertThrows(IOException.class, () -> damaged.put(east, new Lock(buddy, null, null)));
        assertTrue(Files.isRegularFile(pending.resolve("transaction.yml")));
        assertArrayEquals(part, Files.readAllBytes(westFile()));
    }
}
