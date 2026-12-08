package at.esoren.vystormlocks;

import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SplitLockStoreTest {
    @TempDir Path dir;
    final UUID world = UUID.randomUUID(), owner = UUID.randomUUID(), buddy = UUID.randomUUID();
    final String west = LockStore.key(world, -1, 64, 0), east = LockStore.key(world, 0, 64, 0);
    Path legacy() { return dir.resolve("locks.yml"); }
    Path westFile() { return dir.resolve("parts/" + world + "/r.-1.0.yml"); }
    LockStore open() { return SplitLockStore.open(legacy(), LockStore::saveYaml, null); }

    @Test void firstJournaledLockCommitsSplitStorageBeforeTheFirstSnapshot() throws Exception {
        var store = open().deferWrites(task -> {});
        store.put(west, new LockStore.Lock(owner, null, null));
        assertFalse(Files.exists(westFile()));
        new LockStore(legacy(), LockStore::saveYaml).put(east, new LockStore.Lock(buddy, null, null));

        var restarted = open();
        assertFalse(restarted.recoveryRequired());
        assertEquals(owner, restarted.get(west).orElseThrow().owner());
        assertTrue(restarted.get(east).isEmpty());
    }

    @Test void migrateSnapshotAndPendingJournalOnce() throws Exception {
        var old = new LockStore(legacy(), LockStore::saveYaml);
        old.put(west, new LockStore.Lock(owner, null, null).withPassword("secret"));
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
        new LockStore(legacy(), LockStore::saveYaml).put(west, new LockStore.Lock(owner, null, null));
        byte[] before = Files.readAllBytes(legacy());
        var failed = SplitLockStore.open(legacy(), (path, yaml) -> { throw new IOException("disk full"); }, null);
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
        store.put(west, new LockStore.Lock(owner, null, null));
        store.put(east, new LockStore.Lock(buddy, null, null));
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

    @Test void failedSnapshotKeepsPreviousFileAndJournal() throws Exception {
        open().put(west, new LockStore.Lock(owner, null, null));
        byte[] previous = Files.readAllBytes(westFile());
        var store = SplitLockStore.open(legacy(), (path, yaml) -> { throw new IOException("disk full"); }, null)
                .deferWrites(Runnable::run);
        store.put(west, new LockStore.Lock(buddy, null, null));
        store.flush();
        assertArrayEquals(previous, Files.readAllBytes(westFile()));
        assertEquals(buddy, open().get(west).orElseThrow().owner());
    }

    @Test void serializationFailureKeepsOldPartAndRemovesItsTemporaryFile() throws Exception {
        open().put(west, new LockStore.Lock(owner, null, null));
        Path part = westFile();
        byte[] before = Files.readAllBytes(part);
        var broken = new org.bukkit.configuration.file.YamlConfiguration() {
            @Override public void save(java.io.File temp) throws IOException {
                Files.writeString(temp.toPath(), "half-written snapshot");
                throw new IOException("injected partial write");
            }
        };
        assertThrows(IOException.class, () -> LockStore.saveYaml(part, broken));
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
        store.put(east, new LockStore.Lock(buddy, null, null));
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
        damaged.put(east, new LockStore.Lock(owner, null, null));
        damaged.restore(damaged.readRepair());
        assertTrue(open().isBuddy(owner, buddy));
        assertEquals(owner, open().get(east).orElseThrow().owner());
    }

    @Test void journalDamageAndMissingKnownRegionAreLocal() throws Exception {
        var store = open();
        store.put(west, new LockStore.Lock(owner, null, null));
        Path part = westFile();
        Path journal = Path.of(part + ".journal");
        Files.write(journal.resolve("00000000000000000088.entry"), new byte[]{1});
        var damaged = open();
        assertTrue(damaged.recoveryRequired(west));
        damaged.put(east, new LockStore.Lock(buddy, null, null));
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
        initial.put(west, new LockStore.Lock(owner, null, null));
        initial.put(east, new LockStore.Lock(owner, null, null));
        var interrupted = SplitLockStore.open(legacy(), (path, yaml) -> {
            if (path.equals(westFile())) throw new IOException("injected write failure");
            LockStore.saveYaml(path, yaml);
        }, null);
        interrupted.transfer(java.util.Map.of(west, interrupted.get(west).orElseThrow(),
                east, interrupted.get(east).orElseThrow()), buddy);
        assertTrue(interrupted.pending());
        var reopened = open();
        assertEquals(buddy, reopened.get(west).orElseThrow().owner());
        assertEquals(buddy, reopened.get(east).orElseThrow().owner());
        assertFalse(Files.exists(dir.resolve("parts/.pending")));
    }

    @Test void unrelatedRegionIsNeverWrittenForOneChange() throws Exception {
        var store = open();
        store.put(east, new LockStore.Lock(owner, null, null));
        store.put(west, new LockStore.Lock(buddy, null, null));
        var writes = new java.util.ArrayList<Path>();
        var loaded = SplitLockStore.open(legacy(), (path, yaml) -> {
            writes.add(path);
            LockStore.saveYaml(path, yaml);
        }, null);
        loaded.remove(west);
        assertEquals(java.util.List.of(westFile()), writes);
    }
}
