package at.esoren.vystormlocks;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import at.esoren.vystormlocks.locks.menu.LocksChest;
import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.compat.CompatInterface;
import java.util.List;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

/** Stopping or reloading closes the locks chest menu, so no icon can be taken out of a menu nobody answers any more. */
class MenusClosedOnStopTest {
    @Test void givenTheLocksMenuOpen_whenThePluginStops_thenItIsClosedButAWorldChestStaysOpen() throws Exception {
        JavaPlugin host = mock(JavaPlugin.class);
        LocksPlugin plugin = new LocksPlugin(host);
        API core = mock(API.class);
        when(core.compat()).thenReturn(mock(CompatInterface.class, CALLS_REAL_METHODS));
        var hub = LocksPlugin.class.getDeclaredField("core");
        hub.setAccessible(true);
        hub.set(plugin, core);
        Server server = mock(Server.class);
        when(host.getServer()).thenReturn(server);
        when(host.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        Player player = mock(Player.class);
        doReturn(List.of(player)).when(server).getOnlinePlayers();
        InventoryView view = mock(InventoryView.class);
        Inventory top = mock(Inventory.class);
        when(player.getOpenInventory()).thenReturn(view);
        when(view.getTopInventory()).thenReturn(top);

        when(top.getHolder()).thenReturn((InventoryHolder) mock(LocksChest.class));
        plugin.onDisable();
        when(top.getHolder()).thenReturn(mock(org.bukkit.block.Chest.class));
        plugin.onDisable();

        verify(player, times(1)).closeInventory();
        assertFalse(LocksPlugin.ownMenu(null));
    }
}
