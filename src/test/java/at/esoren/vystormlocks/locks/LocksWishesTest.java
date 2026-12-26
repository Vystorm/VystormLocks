package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.LockLimits;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.storage.LockStore;
import at.esoren.vystormlocks.locks.storage.LockYaml;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Locks 1.9.0, the wishes of other lock plugins' users: deposit-only and view-only containers, lock limits per rank,
 * locked doors, and hopper checks that make no block state. Runs on any thread with isolated fixtures.
 */
class LocksWishesTest {
    private static final Access P = Access.PRIVATE, D = Access.DEPOSIT, V = Access.VIEW;

    // ---- access modes ----------------------------------------------------------------------------------------------

    @Test void givenDepositOnly_whenClicking_thenItemsGoInButNeverOut() {
        for (String put : List.of("PLACE_ALL", "PLACE_ONE", "PLACE_SOME", "NOTHING")) assertTrue(LimitedAccess.allowsClick(D, put, true, false), put);
        for (String take : List.of("PICKUP_ALL", "PICKUP_HALF", "PICKUP_ONE", "PICKUP_SOME", "SWAP_WITH_CURSOR", "MOVE_TO_OTHER_INVENTORY",
                "DROP_ALL_SLOT", "DROP_ONE_SLOT", "CLONE_STACK", "UNKNOWN", "SOME_FUTURE_ACTION")) assertFalse(LimitedAccess.allowsClick(D, take, true, false), take);
        // number key: only into an empty slot (otherwise it swaps the container's item out)
        assertTrue(LimitedAccess.allowsClick(D, "HOTBAR_SWAP", true, true));
        assertFalse(LimitedAccess.allowsClick(D, "HOTBAR_SWAP", true, false));
        // in the own inventory: everything, shift-click moves into the container, double-click would collect from it
        assertTrue(LimitedAccess.allowsClick(D, "PICKUP_ALL", false, false));
        assertTrue(LimitedAccess.allowsClick(D, "MOVE_TO_OTHER_INVENTORY", false, false));
        assertFalse(LimitedAccess.allowsClick(D, "COLLECT_TO_CURSOR", false, false));
    }

    @Test void givenViewOnly_whenClicking_thenNothingInTheContainerChanges() {
        for (String any : List.of("PLACE_ALL", "PICKUP_ALL", "HOTBAR_SWAP", "MOVE_TO_OTHER_INVENTORY", "SWAP_WITH_CURSOR"))
            assertFalse(LimitedAccess.allowsClick(V, any, true, true), any);
        assertFalse(LimitedAccess.allowsClick(V, "MOVE_TO_OTHER_INVENTORY", false, false), "shift-click into the container");
        assertFalse(LimitedAccess.allowsClick(V, "COLLECT_TO_CURSOR", false, false));
        assertTrue(LimitedAccess.allowsClick(V, "PICKUP_ALL", false, false), "own inventory stays usable");
        assertFalse(LimitedAccess.allowsClick(P, "PICKUP_ALL", false, false));
    }

    @Test void givenTwoHalves_whenTheyDiffer_thenTheStricterModeApplies() {
        assertEquals(D, LimitedAccess.stricter(null, D));
        assertEquals(V, LimitedAccess.stricter(D, V));
        assertEquals(V, LimitedAccess.stricter(V, D));
        assertEquals(P, LimitedAccess.stricter(D, P));
        assertEquals(D, D.next().next().next());
        assertEquals(P, Access.of("nonsense"));
        assertEquals(V, Access.of(" VIEW "));
    }

    @Test void givenADoubleChestInventory_whenItsLocationIsBetweenTheHalves_thenTheViewKnowsIt() {
        World world = mock(World.class);
        UUID id = UUID.randomUUID();
        when(world.getUID()).thenReturn(id);
        var view = new LimitedAccess.View(Set.of(LockStore.key(id, -11, 64, 3), LockStore.key(id, -10, 64, 3)), D);
        assertTrue(view.shows(new Location(world, -10.5, 64, 3.5)));
        assertTrue(view.shows(new Location(world, -10, 64, 3)));
        assertFalse(view.shows(new Location(world, -12, 64, 3)));
        assertFalse(view.shows(null));
    }

    @Test void givenAnAccessMode_whenSavedAndJournaled_thenItSurvivesRestartsAndPasswordChanges(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("locks.yml");
        UUID world = UUID.randomUUID(), owner = UUID.randomUUID();
        String key = LockStore.key(world, 1, 64, 1), other = LockStore.key(world, 2, 64, 1);
        // the whole file
        LockStore store = new LockStore(file, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        store.put(key, new Lock(owner, null, null).withAccess(D));
        store.put(other, new Lock(owner, null, null));
        LockStore again = new LockStore(file, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertEquals(D, again.get(key).orElseThrow().access());
        assertEquals(P, again.get(other).orElseThrow().access());
        assertEquals(D, again.get(key).orElseThrow().withPassword("sesam").access(), "a password keeps the mode");
        // only the journal (deferred writes never ran)
        Path journaled = dir.resolve("j").resolve("locks.yml");
        java.nio.file.Files.createDirectories(journaled.getParent());
        LockStore deferred = new LockStore(journaled, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).deferWrites(task -> {});
        deferred.put(key, new Lock(owner, null, null).withAccess(V));
        assertEquals(V, new LockStore(journaled, LockYaml::saveYaml, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).get(key).orElseThrow().access());
    }

    @Test void givenAPluginWithAccessModesOff_whenAskingTheMode_thenEveryLockIsPrivate() {
        LocksPlugin plugin = mock(LocksPlugin.class);
        when(plugin.accessOf(any())).thenCallRealMethod();
        when(plugin.on(any())).thenReturn(false);
        assertEquals(P, plugin.accessOf(new Lock(UUID.randomUUID(), null, null).withAccess(D)));
        when(plugin.on(Feature.ACCESS_MODES)).thenReturn(true);
        assertEquals(D, plugin.accessOf(new Lock(UUID.randomUUID(), null, null).withAccess(D)));
    }

    // ---- limits ----------------------------------------------------------------------------------------------------

    @Test void givenRanksAndNumbers_whenAskingTheLimit_thenTheHighestWinsAndZeroMeansNone() {
        assertEquals(0, LockLimits.limit(0, Map.of("vip", 50), p -> true, List.of()), "default 0: no limit at all");
        assertEquals(20, LockLimits.limit(20, Map.of("vip", 50), p -> false, List.of()));
        assertEquals(50, LockLimits.limit(20, Map.of("vip", 50, "mod", 30), p -> !p.endsWith("mod"), List.of()));
        assertEquals(80, LockLimits.limit(20, Map.of("vip", 50), p -> true, List.of("vystormlocks.limit.80", "vystormlocks.limit.vip")));
        assertEquals(0, LockLimits.limit(20, Map.of("staff", 0), p -> true, List.of()), "a rank with 0 is unlimited");
        assertEquals(20, LockLimits.limit(20, Map.of(), p -> true, List.of("vystormlocks.limit.abc", "other.node.5")));
    }

    // ---- doors and double chests without block states -------------------------------------------------------------

    @Test void givenADoor_whenAskingItsParts_thenBothHalvesShareTheLock() {
        Block lower = mock(Block.class), upper = mock(Block.class);
        Door lowerData = mock(Door.class), upperData = mock(Door.class);
        when(lower.getType()).thenReturn(Material.OAK_DOOR);
        when(upper.getType()).thenReturn(Material.OAK_DOOR);
        when(lower.getBlockData()).thenReturn(lowerData);
        when(upper.getBlockData()).thenReturn(upperData);
        when(lowerData.getHalf()).thenReturn(Bisected.Half.BOTTOM);
        when(upperData.getHalf()).thenReturn(Bisected.Half.TOP);
        when(lower.getRelative(BlockFace.UP)).thenReturn(upper);
        when(upper.getRelative(BlockFace.DOWN)).thenReturn(lower);
        assertEquals(List.of(lower, upper), Containers.parts(lower, b -> { throw new AssertionError("no block state for doors"); }));
        assertEquals(List.of(upper, lower), Containers.parts(upper, b -> { throw new AssertionError("no block state for doors"); }));
        Block trapdoor = mock(Block.class);
        when(trapdoor.getType()).thenReturn(Material.OAK_TRAPDOOR);
        assertEquals(List.of(trapdoor), Containers.parts(trapdoor, b -> { throw new AssertionError(); }));
    }

    @Test void givenADoubleChestWithClearData_whenAskingItsParts_thenNoBlockStateIsMade() {
        Block left = mock(Block.class), right = mock(Block.class);
        org.bukkit.block.data.type.Chest leftData = mock(org.bukkit.block.data.type.Chest.class), rightData = mock(org.bukkit.block.data.type.Chest.class);
        when(left.getType()).thenReturn(Material.CHEST);
        when(right.getType()).thenReturn(Material.CHEST);
        when(left.getBlockData()).thenReturn(leftData);
        when(right.getBlockData()).thenReturn(rightData);
        when(leftData.getType()).thenReturn(org.bukkit.block.data.type.Chest.Type.LEFT);
        when(rightData.getType()).thenReturn(org.bukkit.block.data.type.Chest.Type.RIGHT);
        when(leftData.getFacing()).thenReturn(BlockFace.NORTH);
        when(rightData.getFacing()).thenReturn(BlockFace.NORTH);
        // vanilla: the LEFT half of a chest facing north has its partner to the east
        when(left.getRelative(BlockFace.EAST)).thenReturn(right);
        when(right.getRelative(BlockFace.WEST)).thenReturn(left);
        assertEquals(List.of(left, right), Containers.parts(left, b -> { throw new AssertionError("block state made"); }));
        assertEquals(List.of(right, left), Containers.parts(right, b -> { throw new AssertionError("block state made"); }));
        // a single chest
        Block single = mock(Block.class);
        org.bukkit.block.data.type.Chest singleData = mock(org.bukkit.block.data.type.Chest.class);
        when(single.getType()).thenReturn(Material.CHEST);
        when(single.getBlockData()).thenReturn(singleData);
        when(singleData.getType()).thenReturn(org.bukkit.block.data.type.Chest.Type.SINGLE);
        assertEquals(List.of(single), Containers.parts(single, b -> { throw new AssertionError("block state made"); }));
    }

    @Test void givenAWildcardPattern_whenAskedOften_thenTheAnswerIsRememberedAndStaysRight() {
        var patterns = Patterns.of(List.of("CHEST", "*_SHULKER_BOX"));
        for (int i = 0; i < 3; i++) {
            assertTrue(patterns.matches("RED_SHULKER_BOX"));
            assertFalse(patterns.matches("STONE"));
            assertTrue(patterns.matches("CHEST"));
        }
        assertEquals(Map.of("RED_SHULKER_BOX", true, "STONE", false), Map.copyOf(patterns.seen()));
    }
}
