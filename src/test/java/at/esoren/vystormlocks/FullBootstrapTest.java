package at.esoren.vystormlocks;

import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FullBootstrapTest {
    @Test void exposesTheActiveImplementation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) {
        var host = mock(LocksBootstrap.class, CALLS_REAL_METHODS);
        var server = mock(Server.class);
        var plugins = mock(PluginManager.class);
        var core = mock(Plugin.class);
        doReturn(folder.toFile()).when(host).getDataFolder();
        doReturn(java.util.logging.Logger.getAnonymousLogger()).when(host).getLogger();
        doReturn("Fixture").when(host).getName();
        doReturn(server).when(host).getServer();
        when(server.getPluginManager()).thenReturn(plugins);
        when(plugins.getPlugin("vystorm_core")).thenReturn(core);
        when(core.isEnabled()).thenReturn(true);
        when(core.getDescription()).thenReturn(new PluginDescriptionFile("vystorm_core", "0.79.1", "test.Core"));
        try (var full = mockConstruction(LocksPlugin.class)) {
            host.onEnable();
            assertSame(full.constructed().getFirst(), host.fullPlugin());
            host.onDisable();
            assertNull(host.fullPlugin());
        }
        when(plugins.getPlugin("vystorm_core")).thenReturn(null);
        try (var lite = mockConstruction(LiteMode.class)) {
            host.onEnable();
            assertNull(host.fullPlugin());
            host.onDisable();
        }
    }
}
