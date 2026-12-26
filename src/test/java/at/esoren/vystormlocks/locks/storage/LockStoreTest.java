package at.esoren.vystormlocks.locks.storage;

import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises lock store on any thread with isolated fixtures. */
class LockStoreTest {
    @Test
    void locksPasswordsAndBuddiesSurviveARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("locks.yml");
        UUID world = UUID.randomUUID(), owner = UUID.randomUUID(), buddy = UUID.randomUUID();
        LockStore store = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        String key = LockStore.key(world, 10, -60, -3);
        store.put(key, new Lock(owner, null, null).withPassword("sesam"));
        store.addBuddy(owner, buddy);
        LockStore again = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        Lock lock = again.get(key).orElseThrow();
        assertEquals(owner, lock.owner());
        assertEquals(java.util.Set.of(owner), again.sharedBy(buddy));
        assertEquals(java.util.Set.of(owner), again.notices(buddy));
        again.notified(owner, buddy);
        assertTrue(new LockStore(file, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).notices(buddy).isEmpty());
        assertTrue(lock.matches("sesam"));
        assertFalse(lock.matches("Sesam"));
        assertFalse(lock.matches(null));
        assertFalse(lock.hash().contains("sesam"), "only a hash is stored");
        assertTrue(again.isBuddy(owner, buddy));
        assertFalse(again.isBuddy(buddy, owner));
        assertFalse(lock.withPassword(null).hasPassword());
        assertTrue(again.removeBuddy(owner, buddy));
        assertTrue(again.remove(key));
        assertTrue(new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).get(key).isEmpty());
    }

    /** Counts whole-file writes and keeps them real, so the file can be read back. */
    static final class CountingFiles implements Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface {
        int writes;
        @Override public void write(Path file, org.bukkit.configuration.file.FileConfiguration configuration) throws java.io.IOException {
            writes++;
            Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT.write(file, configuration);
        }
    }

    @Test
    void givenDeferredWritesWhenManyContainersChangeThenOneWriteHoldsThemAll(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("locks.yml");
        CountingFiles files = new CountingFiles();
        List<Runnable> queued = new java.util.ArrayList<>();
        LockStore store = new LockStore(file, files::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).deferWrites(queued::add);
        UUID world = UUID.randomUUID(), owner = UUID.randomUUID(), buddy = UUID.randomUUID();
        for (int i = 0; i < 200; i++) store.put(LockStore.key(world, i, 64, 0), new Lock(owner, null, null));
        store.addBuddy(owner, buddy);
        store.remove(LockStore.key(world, 0, 64, 0));
        assertEquals(0, files.writes, "a change alone writes nothing");
        assertTrue(store.pending());

        store.flush();
        assertFalse(store.pending());
        store.put(LockStore.key(world, 999, 64, 0), new Lock(owner, null, null)); // after the copy was taken
        assertEquals(1, queued.size());
        queued.remove(0).run();
        assertEquals(1, files.writes, "202 changes, one write");
        LockStore read = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertEquals(200, read.size());
        assertTrue(read.isBuddy(owner, buddy));
        assertTrue(read.get(LockStore.key(world, 999, 64, 0)).isPresent(), "the journal includes changes since the snapshot");

        store.flush();
        queued.remove(0).run();
        store.flush();
        assertTrue(queued.isEmpty(), "nothing changed, nothing written");
        assertEquals(2, files.writes);
        assertEquals(200, new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).size());
    }

    @Test
    void givenDeferredWritesWhenThePluginStopsThenNothingIsLost(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("locks.yml");
        java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor();
        LockStore store = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).deferWrites(writer);
        UUID world = UUID.randomUUID(), owner = UUID.randomUUID();
        store.put(LockStore.key(world, 1, 64, 1), new Lock(owner, null, null));
        store.flush();
        store.put(LockStore.key(world, 2, 64, 2), new Lock(owner, null, null).withPassword("sesam")); // never flushed
        store.close();
        assertTrue(writer.isTerminated());
        LockStore read = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertEquals(2, read.size());
        assertTrue(read.get(LockStore.key(world, 2, 64, 2)).orElseThrow().matches("sesam"));

        store.remove(LockStore.key(world, 1, 64, 1)); // after close: written at once
        assertEquals(1, new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).size());
    }

    @Test
    void givenAFailedDeferredWriteThenTheNextFlushTriesAgain(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("locks.yml");
        boolean[] fail = {true};
        Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface flaky = new Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface() {
            @Override public void write(Path f, org.bukkit.configuration.file.FileConfiguration c) throws java.io.IOException {
                if (fail[0]) throw new java.io.IOException("disk full");
                DEFAULT.write(f, c);
            }
        };
        LockStore store = new LockStore(file, flaky::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).deferWrites(Runnable::run);
        store.put(LockStore.key(UUID.randomUUID(), 1, 2, 3), new Lock(UUID.randomUUID(), null, null));
        store.flush();
        assertTrue(store.pending(), "a failed write keeps the changes pending");
        assertTrue(store.saveProblem().contains("disk full"));
        fail[0] = false;
        store.flush();
        assertFalse(store.pending());
        assertNull(store.saveProblem());
        assertEquals(1, new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).size());
    }

    @Test void reservedLocationsAndSelectedGuestsSurviveRestart(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("locks.yml");
        UUID owner = UUID.randomUUID(), guest = UUID.randomUUID();
        var store = new LockStore(path, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        var lock = new Lock(owner, null, null).withPassword("acorn");
        store.put("00000000-0000-0000-0000-000000000001:1:2:3", lock);
        store.put("00000000-0000-0000-0000-000000000001:4:5:6", lock);
        store.reserve(List.of("00000000-0000-0000-0000-000000000001:7:8:9"), true);
        store.share(java.util.Map.of("00000000-0000-0000-0000-000000000001:1:2:3", lock), guest, true);
        store = new LockStore(path, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertTrue(store.reserved("00000000-0000-0000-0000-000000000001:7:8:9"));
        assertTrue(store.get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow().guests().contains(guest));
        assertTrue(store.get("00000000-0000-0000-0000-000000000001:4:5:6").orElseThrow().guests().isEmpty());
        var shared = store.get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow();
        store.share(java.util.Map.of("00000000-0000-0000-0000-000000000001:1:2:3", shared), guest, false);
        assertTrue(store.get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow().guests().isEmpty());
        store.reserve(List.of("00000000-0000-0000-0000-000000000001:7:8:9"), false);
        assertFalse(store.reserved("00000000-0000-0000-0000-000000000001:7:8:9"));
        assertTrue(store.history.find("protect").isEmpty());
        assertFalse(store.history.find("00000000-0000-0000-0000-000000000001:1:2:3").isEmpty());
        assertTrue(store.history.find("acorn").isEmpty());
    }

    @Test void transferPreservesPasswordAndRefusesChangedSelections(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("locks.yml");
        LockStore store = new LockStore(path, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        UUID owner = UUID.randomUUID(), successor = UUID.randomUUID();
        var lock = new Lock(owner, null, null).withPassword("acorn");
        store.put("00000000-0000-0000-0000-000000000001:1:2:3", lock);
        var selected = java.util.Map.of("00000000-0000-0000-0000-000000000001:1:2:3", lock);
        store.transfer(selected, successor);
        var moved = new LockStore(path, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow();
        assertEquals(successor, moved.owner());
        assertTrue(moved.matches("acorn"));
        assertThrows(java.io.IOException.class, () -> store.transfer(selected, owner));
    }

    @Test
    void materialPatterns() {
        List<String> p = List.of("CHEST", "*SHULKER_BOX", "BARREL");
        assertTrue(Patterns.of(p).matches("CHEST"));
        assertFalse(Patterns.of(p).matches("TRAPPED_CHEST"));
        assertTrue(Patterns.of(p).matches("RED_SHULKER_BOX"));
        assertTrue(Patterns.of(p).matches("SHULKER_BOX"));
        assertFalse(Patterns.of(p).matches("ENDER_CHEST"));
    }
}
