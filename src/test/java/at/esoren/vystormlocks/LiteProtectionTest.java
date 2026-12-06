package at.esoren.vystormlocks;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.mockito.Mockito.*;

class LiteProtectionTest {
    @TempDir Path data;

    @Test void noticeIsSentOnlyToJoiningOperators() {
        var mode = new LiteMode(data.resolve("locks.yml"), Logger.getAnonymousLogger());
        var event = mock(org.bukkit.event.player.PlayerJoinEvent.class);
        var player = mock(Player.class);
        when(event.getPlayer()).thenReturn(player);
        when(player.isOp()).thenReturn(false, true);
        mode.join(event);
        verify(player, never()).sendMessage(LiteMode.NOTICE);
        mode.join(event);
        verify(player).sendMessage(LiteMode.NOTICE);
    }

    @Test void existingFullModePasswordAndBuddiesSurviveLiteChanges() throws Exception {
        Path file = data.resolve("locks.yml");
        UUID owner = UUID.randomUUID(), buddy = UUID.randomUUID(), worldId = UUID.randomUUID();
        var original = new LockStore(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write);
        String existing = LockStore.key(worldId, 0, 0, 0);
        original.put(existing, new LockStore.Lock(owner, null, null).withPassword("acorn"));
        original.addBuddy(owner, buddy);
        var mode = new LiteMode(file, Logger.getAnonymousLogger());
        var barrel = mock(Block.class);
        var world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(barrel.getWorld()).thenReturn(world);
        when(barrel.getType()).thenReturn(Material.BARREL);
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(buddy);
        var open = mock(PlayerInteractEvent.class);
        when(open.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(open.getClickedBlock()).thenReturn(barrel);
        when(open.getPlayer()).thenReturn(player);
        mode.interact(open);
        verify(open).setCancelled(true);

        when(barrel.getX()).thenReturn(3);
        when(player.hasPermission("vystormlocks.use")).thenReturn(true);
        var place = mock(BlockPlaceEvent.class);
        when(place.getBlockPlaced()).thenReturn(barrel);
        when(place.getPlayer()).thenReturn(player);
        mode.placed(place);
        var full = SplitLockStore.open(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT::write, null);
        org.junit.jupiter.api.Assertions.assertTrue(full.get(existing).orElseThrow().matches("acorn"));
        org.junit.jupiter.api.Assertions.assertTrue(full.isBuddy(owner, buddy));
        org.junit.jupiter.api.Assertions.assertEquals(buddy, full.get(LockStore.key(worldId, 3, 0, 0)).orElseThrow().owner());
    }

    @Test void ownerLockSurvivesRestartAndOwnerCanRemoveIt() throws Exception {
        var file = data.resolve("locks.yml");
        var mode = new LiteMode(file, Logger.getAnonymousLogger());
        var barrel = mock(Block.class);
        var world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(barrel.getWorld()).thenReturn(world);
        when(barrel.getType()).thenReturn(Material.BARREL);
        var owner = mock(Player.class);
        when(owner.getUniqueId()).thenReturn(UUID.randomUUID());
        when(owner.hasPermission("vystormlocks.use")).thenReturn(true);
        var place = mock(BlockPlaceEvent.class);
        when(place.getPlayer()).thenReturn(owner);
        when(place.getBlockPlaced()).thenReturn(barrel);
        mode.placed(place);

        var reloaded = new LiteMode(file, Logger.getAnonymousLogger());
        var stranger = mock(Player.class);
        when(stranger.getUniqueId()).thenReturn(UUID.randomUUID());
        var open = mock(PlayerInteractEvent.class);
        when(open.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(open.getClickedBlock()).thenReturn(barrel);
        when(open.getPlayer()).thenReturn(owner, stranger);
        reloaded.interact(open);
        verify(open, never()).setCancelled(true);
        reloaded.interact(open);
        verify(open).setCancelled(true);

        var breaking = mock(BlockBreakEvent.class);
        when(breaking.getBlock()).thenReturn(barrel);
        when(breaking.getPlayer()).thenReturn(stranger);
        reloaded.breaking(breaking);
        verify(breaking).setCancelled(true);
        when(breaking.getPlayer()).thenReturn(owner);
        reloaded.broken(breaking);
        clearInvocations(open);
        new LiteMode(file, Logger.getAnonymousLogger()).interact(open);
        verify(open, never()).setCancelled(true);
    }
}
