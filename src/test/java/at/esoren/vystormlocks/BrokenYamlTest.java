package at.esoren.vystormlocks;

import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.storage.LockStore;
import at.esoren.vystormlocks.locks.storage.LockYaml;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A config.yml or locks.yml with a YAML error is never saved over (1.3.1). */
class BrokenYamlTest {
    private static final String BROKEN = "# my locks\nprotect:\n  - CHEST\nthis line has no colon\nauto-protect: true\n";
    @TempDir Path dir;
    /** Bukkit's loadConfiguration logs through Bukkit.getLogger(), which needs a server. */
    private org.mockito.MockedStatic<org.bukkit.Bukkit> bukkit;

    @BeforeEach void bukkitLogger() {
        bukkit = mockStatic(org.bukkit.Bukkit.class);
        bukkit.when(org.bukkit.Bukkit::getLogger).thenReturn(Logger.getLogger("Bukkit"));
    }

    @AfterEach void closeBukkit() { bukkit.close(); }

    private final org.bukkit.plugin.java.JavaPlugin host = mock(org.bukkit.plugin.java.JavaPlugin.class);

    private LocksPlugin plugin(AtomicReference<FileConfiguration> config) throws Exception {
        LocksPlugin plugin = new LocksPlugin(host);
        File configFile = dir.resolve("config.yml").toFile();
        doReturn(dir.toFile()).when(host).getDataFolder();
        doReturn(Logger.getLogger("BrokenYamlTest")).when(host).getLogger();
        doAnswer(call -> config.get()).when(host).getConfig();
        doAnswer(call -> { config.set(bukkitLoad(configFile)); return null; }).when(host).reloadConfig();
        doAnswer(call -> { config.get().save(configFile); return null; }).when(host).saveConfig();
        return plugin;
    }

    /** Bukkit's YamlConfiguration.loadConfiguration without a server: a parse error only gives an empty config. */
    static YamlConfiguration bukkitLoad(File file) {
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.load(file); } catch (Exception logged) { /* Bukkit logs it and returns what it has */ }
        return yaml;
    }

    @Test void givenABrokenConfig_whenTheStartReadsIt_thenTheFileIsByteIdentical() throws Exception {
        Path config = Files.writeString(dir.resolve("config.yml"), BROKEN);
        LocksPlugin plugin = plugin(new AtomicReference<>(new YamlConfiguration()));
        assertFalse(plugin.readConfig());
        verify(host, never()).saveConfig();
        assertArrayEquals(BROKEN.getBytes(), Files.readAllBytes(config));
    }

    @Test void givenABrokenConfig_whenReloaded_thenTheLastGoodSettingsStayAndTheProblemNamesLineAndColumn() throws Exception {
        Path config = Files.writeString(dir.resolve("config.yml"), BROKEN);
        YamlConfiguration good = new YamlConfiguration();
        good.set("protect", List.of("BARREL"));
        LocksPlugin plugin = plugin(new AtomicReference<>(good));
        Field loaded = LocksPlugin.class.getDeclaredField("configLoaded");
        loaded.setAccessible(true);
        loaded.set(plugin, true);
        plugin.loadSettings();
        assertArrayEquals(BROKEN.getBytes(), Files.readAllBytes(config));
        verify(host, never()).reloadConfig();
        assertEquals(List.of("BARREL"), plugin.getConfig().getStringList("protect"), "last good settings");
        assertEquals("line 5, column 1: could not find expected ':'", plugin.configProblem());
    }

    @Test void coldStartUsesLastValidatedConfig() throws Exception {
        Path config = Files.writeString(dir.resolve("config.yml"), "passwords: false\n");
        assertTrue(plugin(new AtomicReference<>(new YamlConfiguration())).readConfig());
        Files.writeString(config, BROKEN);
        LocksPlugin restarted = plugin(new AtomicReference<>(new YamlConfiguration()));
        restarted.loadSettings();
        assertFalse(restarted.passwords());
        assertEquals(BROKEN, Files.readString(config));
    }

    @Test void corruptedFileRecoversLastSavedLocks() throws Exception {
        Path file = dir.resolve("locks.yml");
        UUID owner = UUID.randomUUID();
        LockStore store = new LockStore(file, AtomicFilesInterface.DEFAULT::write);
        store.put("00000000-0000-0000-0000-000000000001:1:2:3", new Lock(owner, null, null));
        Files.writeString(file, BROKEN);
        LockStore recovered = new LockStore(file, AtomicFilesInterface.DEFAULT::write);
        assertEquals(owner, recovered.get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow().owner());
        assertEquals(BROKEN, Files.readString(file));
    }

    @Test void repairRefusesStaleReviewAndReplacesOnlyOnExplicitRestore() throws Exception {
        Path file = dir.resolve("locks.yml");
        UUID owner = UUID.randomUUID(), restored = UUID.randomUUID();
        LockStore store = new LockStore(file, LockYaml::saveYaml);
        store.put("00000000-0000-0000-0000-000000000001:1:2:3", new Lock(owner, null, null));
        new LockStore(dir.resolve("locks.repaired.yml"), LockYaml::saveYaml)
                .put("00000000-0000-0000-0000-000000000001:2:3:4", new Lock(restored, null, null));
        var candidate = store.readRepair();
        assertEquals(1, candidate.size());
        store.addBuddy(owner, restored);
        assertThrows(java.io.IOException.class, () -> store.restore(candidate));
        store.restore(store.readRepair());
        assertTrue(store.get("00000000-0000-0000-0000-000000000001:1:2:3").isEmpty());
        assertEquals(restored, new LockStore(file, LockYaml::saveYaml).get("00000000-0000-0000-0000-000000000001:2:3:4").orElseThrow().owner());
        assertEquals(owner, new LockStore(dir.resolve("locks.before-restore.yml"), LockYaml::saveYaml).get("00000000-0000-0000-0000-000000000001:1:2:3").orElseThrow().owner());
    }

    @Test void corruptJournalKeepsProtectionClosedAndCanBeRepaired() throws Exception {
        Path file = dir.resolve("locks.yml");
        UUID owner = UUID.randomUUID();
        String key = LockStore.key(UUID.randomUUID(), 1, 2, 3);
        LockStore original = new LockStore(file, LockYaml::saveYaml);
        original.put(key, new Lock(owner, null, null));
        Path journal = Files.createDirectory(dir.resolve("locks.yml.journal"));
        Files.write(journal.resolve("00000000000000000001.entry"), new byte[]{1});
        LockStore damaged = new LockStore(file, LockYaml::saveYaml);
        assertTrue(damaged.recoveryRequired());
        Files.copy(file, dir.resolve("locks.repaired.yml"));
        damaged.restore(damaged.readRepair());
        LockStore reopened = new LockStore(file, LockYaml::saveYaml);
        assertFalse(reopened.recoveryRequired());
        assertEquals(owner, reopened.get(key).orElseThrow().owner());
    }

    @Test void invalidBuddyKeepsValidSiblingsAndOriginalFile() throws Exception {
        UUID owner = UUID.randomUUID(), buddy = UUID.randomUUID();
        Path file = Files.writeString(dir.resolve("locks.yml"), "buddies:\n  " + owner + ": [" + buddy + ", invalid]\n");
        LockStore store = new LockStore(file, AtomicFilesInterface.DEFAULT::write);
        assertTrue(store.isBuddy(owner, buddy));
        store.removeBuddy(owner, buddy);
        assertEquals(1, dir.toFile().listFiles((d, n) -> n.startsWith("locks.yml.broken-")).length);
    }

    @Test void givenABrokenLocksFile_whenLoadedAndLaterChanged_thenItIsCopiedAsideBeforeTheWrite() throws Exception {
        String broken = "locks:\n  world|1|2|3:\n    owner: [" + UUID.randomUUID() + "\n";
        Path file = Files.writeString(dir.resolve("locks.yml"), broken);
        LockStore store = new LockStore(file, AtomicFilesInterface.DEFAULT::write, Logger.getLogger("BrokenYamlTest"));
        assertArrayEquals(broken.getBytes(), Files.readAllBytes(file), "start path");
        assertTrue(store.recoveryRequired());
        assertThrows(java.io.IOException.class, () -> store.put("00000000-0000-0000-0000-000000000001:4:5:6", new Lock(UUID.randomUUID(), null, null)));
        Files.writeString(dir.resolve("locks.repaired.yml"), "locks: {}\n");
        store.restore(store.readRepair());
        assertFalse(store.recoveryRequired());
        File[] copies = dir.toFile().listFiles((d, name) -> name.startsWith("locks.yml.broken-"));
        assertEquals(1, copies.length);
        assertArrayEquals(broken.getBytes(), Files.readAllBytes(copies[0].toPath()));
    }
}
