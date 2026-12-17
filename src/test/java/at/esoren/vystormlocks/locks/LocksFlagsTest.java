package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.RecordingConfigEditor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.region.AreaFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

/** Exercises locks flags on any thread with isolated fixtures. */
class LocksFlagsTest {
    @Test void missingCapabilityAllowsEveryCheckWithoutAccessingCore() {
        LocksFlags flags = LocksFlags.create(false, null, null, null);
        assertTrue(flags.containerLocks(null, null));
        assertTrue(flags.autoLock(null, null));
        assertTrue(flags.worldProtection(null));
    }

    @Test void registersTranslatedFlagsAndAsksAtTheContainer() throws Exception {
        API core = mock(API.class, RETURNS_DEEP_STUBS);
        var registry = core.area().flags();
        Plugin plugin = mock(Plugin.class);
        Lang lang = RecordingConfigEditor.lang("locks");
        Map<String, AreaFlag.Kind> kinds = new java.util.HashMap<>(Map.of("container-locks", AreaFlag.Kind.PLAYER,
                "auto-lock", AreaFlag.Kind.PLAYER, "lock-world-protection", AreaFlag.Kind.WORLD));
        for (String id : java.util.List.of("explosions", "pistons", "fire", "mobs", "hoppers"))
            kinds.put("lock-" + id, AreaFlag.Kind.WORLD);
        Map<String, AreaFlag> handles = new java.util.HashMap<>();
        Set<String> keys = new HashSet<>();
        for (var entry : kinds.entrySet()) {
            String id = entry.getKey();
            keys.add(id);
            keys.add(id + "-desc");
            AreaFlag handle = mock(AreaFlag.class);
            handles.put(id, handle);
            when(registry.register(plugin, id, entry.getValue(), lang.ref("area-flag." + id),
                    lang.ref("area-flag." + id + "-desc"))).thenReturn(handle);
        }
        LocksFlags flags = LocksFlags.create(true, plugin, core, lang);
        Player player = mock(Player.class);
        Block block = mock(Block.class);
        Location at = new Location(null, 2, 64, 7);
        when(block.getLocation()).thenReturn(at);
        assertFalse(flags.enforced(block));
        when(handles.get("lock-fire").explicit(at)).thenReturn(java.util.Optional.of(true));
        assertTrue(flags.worldProtection(block, "fire"));
        assertFalse(flags.worldProtection(block, "mobs"));
        verify(handles.get("container-locks")).allowed(at);
        assertFalse(flags.containerLocks(player, block));
        assertFalse(flags.autoLock(player, block));
        assertFalse(flags.worldProtection(block));
        verify(handles.get("container-locks")).allowedOrTell(player, at);
        verify(handles.get("auto-lock")).allowedOrTell(player, at);
        verify(handles.get("lock-world-protection"), atLeastOnce()).allowed(at);

        try (var files = Files.newDirectoryStream(Path.of("src/main/resources/lang"), "*.yml")) {
            for (Path file : files) {
                var labels = YamlConfiguration.loadConfiguration(file.toFile()).getConfigurationSection("area-flag");
                assertNotNull(labels, file.toString());
                assertEquals(keys, labels.getKeys(false), file.toString());
                for (String key : keys) assertFalse(labels.getString(key, "").isBlank(), file + " " + key);
            }
        }
    }
}
