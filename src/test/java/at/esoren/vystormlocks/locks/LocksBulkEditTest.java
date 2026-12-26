package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.storage.LockStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStageTesting;
import Vystorm.vystorm_core.blocks.BlocksEditedEvent;
import Vystorm.vystorm_core.blocks.EditCause;
import Vystorm.vystorm_core.blocks.EditedChunk;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Chest;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A bulk edit (Core's BlocksEditedEvent, one per chunk) removes the locks of the containers it removed. Runs on any thread with isolated fixtures.
 */
class LocksBulkEditTest {
    private static final UUID OWNER = UUID.randomUUID(), OTHER = UUID.randomUUID();
    @TempDir Path dir;
    private LocksPlugin locks;
    private LockStore store;
    private World world;
    private EventStageTesting harness;
    /** What the world holds after the edit, by "x,y,z"; missing = air. */
    private final Map<String, Material> after = new java.util.HashMap<>();
    private final Plugin writer = EventStageTesting.plugin("VystormBuild");

    @BeforeEach
    void setUp() throws Exception {
        store = new LockStore(dir.resolve("locks.yml"), AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        locks = mock(LocksPlugin.class, CALLS_REAL_METHODS);
        for (var entry : Map.of("store", store, "core", mock(API.class, RETURNS_DEEP_STUBS),
                "patterns", Patterns.of(List.of("CHEST", "BARREL"))).entrySet()) {
            Field field = LocksPlugin.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(locks, entry.getValue());
        }
        var host = mock(org.bukkit.plugin.java.JavaPlugin.class);
        org.mockito.Mockito.when(host.getName()).thenReturn("VystormLocks");
        org.mockito.Mockito.when(host.isEnabled()).thenReturn(true);
        org.mockito.Mockito.doReturn(host).when(locks).host();
        world = mock(World.class);
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.isChunkLoaded(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(true);
        when(world.getBlockAt(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(call -> {
                    Block b = mock(Block.class);
                    when(b.getType()).thenReturn(after.getOrDefault(call.getArgument(0) + "," + call.getArgument(1) + "," + call.getArgument(2), Material.AIR));
                    return b;
                });
        harness = EventStageTesting.detached();
        LocksEdits.register(locks, harness.stages());
    }

    private String key(int x, int y, int z) { return LockStore.key(world.getUID(), x, y, z); }

    private void lock(int x, int y, int z) throws Exception { store.put(key(x, y, z), new Lock(OWNER, null, null)); }

    private static BlockData data(Material material) {
        BlockData d = mock(BlockData.class);
        when(d.getMaterial()).thenReturn(material);
        return d;
    }

    private static Chest chest(Chest.Type type, BlockFace facing) {
        Chest c = mock(Chest.class);
        when(c.getMaterial()).thenReturn(Material.CHEST);
        when(c.getType()).thenReturn(type);
        when(c.getFacing()).thenReturn(facing);
        return c;
    }

    /** One written cell: where, what it was, what it is now. */
    private record Cell(int x, int y, int z, BlockData before, BlockData now) {}

    private void fire(int chunkX, int chunkZ, Cell... cells) {
        for (Cell c : cells) after.put(c.x + "," + c.y + "," + c.z, c.now.getMaterial());
        EditedChunk chunk = mock(EditedChunk.class);
        when(chunk.world()).thenReturn(world);
        when(chunk.chunkX()).thenReturn(chunkX);
        when(chunk.chunkZ()).thenReturn(chunkZ);
        when(chunk.cause()).thenReturn(EditCause.EDIT);
        when(chunk.size()).thenReturn(cells.length);
        for (int i = 0; i < cells.length; i++) {
            when(chunk.x(i)).thenReturn(cells[i].x);
            when(chunk.y(i)).thenReturn(cells[i].y);
            when(chunk.z(i)).thenReturn(cells[i].z);
            when(chunk.before(i)).thenReturn(cells[i].before);
            when(chunk.after(i)).thenReturn(cells[i].now);
        }
        harness.fire(new BlocksEditedEvent(writer, chunk));
    }

    @Test
    void givenLockedChest_whenTheEditMakesItAirOrStone_thenTheLockIsGone() throws Exception {
        lock(4, 64, 5);
        lock(6, 64, 5);
        fire(0, 0, new Cell(4, 64, 5, data(Material.CHEST), data(Material.STONE)), new Cell(6, 64, 5, data(Material.CHEST), data(Material.AIR)));
        assertTrue(store.get(key(4, 64, 5)).isEmpty());
        assertTrue(store.get(key(6, 64, 5)).isEmpty());
        assertEquals(0, store.size());
    }

    @Test
    void givenLockedChest_whenTheEditLeavesTheSameKindOfContainer_thenTheLockStays() throws Exception {
        lock(4, 64, 5);
        fire(0, 0, new Cell(4, 64, 5, data(Material.CHEST), data(Material.CHEST)));
        assertTrue(store.get(key(4, 64, 5)).isPresent());
    }

    @Test
    void givenLockedChest_whenTheEditTurnsItIntoAnotherContainerKind_thenTheLockIsGone() throws Exception {
        lock(4, 64, 5);
        fire(0, 0, new Cell(4, 64, 5, data(Material.CHEST), data(Material.BARREL)));
        assertTrue(store.get(key(4, 64, 5)).isEmpty());
    }

    @Test
    void givenLockedChest_whenTheEditWritesOtherCellsOnly_thenTheLockStays() throws Exception {
        lock(4, 64, 5);
        fire(0, 0, new Cell(4, 65, 5, data(Material.AIR), data(Material.STONE)), new Cell(3, 64, 5, data(Material.AIR), data(Material.STONE)));
        assertTrue(store.get(key(4, 64, 5)).isPresent());
    }

    @Test
    void givenLockInAnotherChunk_whenAChunkIsEdited_thenItIsNotTouched() throws Exception {
        lock(4, 64, 5);          // chunk 0,0
        lock(20, 64, 5);         // chunk 1,0
        lock(-3, 64, -3);        // chunk -1,-1
        fire(1, 0, new Cell(20, 64, 5, data(Material.CHEST), data(Material.AIR)));
        assertTrue(store.get(key(20, 64, 5)).isEmpty());
        assertTrue(store.get(key(4, 64, 5)).isPresent());
        assertTrue(store.get(key(-3, 64, -3)).isPresent());
        fire(-1, -1, new Cell(-3, 64, -3, data(Material.CHEST), data(Material.AIR)));
        assertTrue(store.get(key(-3, 64, -3)).isEmpty());
        assertTrue(store.get(key(4, 64, 5)).isPresent());
    }

    @Test
    void givenLockedDoubleChest_whenTheEditRemovesTheLockedHalf_thenTheLockMovesToTheRemainingHalf() throws Exception {
        // facing north: LEFT half at x, partner (RIGHT) one step west... LEFT partner = clockwise of north = east
        lock(4, 64, 5);
        after.put("5,64,5", Material.CHEST);
        fire(0, 0, new Cell(4, 64, 5, chest(Chest.Type.LEFT, BlockFace.NORTH), data(Material.AIR)));
        assertTrue(store.get(key(4, 64, 5)).isEmpty());
        assertEquals(OWNER, store.get(key(5, 64, 5)).orElseThrow().owner());
    }

    @Test
    void givenLockedRightHalf_whenTheEditRemovesIt_thenTheLockMovesToTheWestForNorthFacing() throws Exception {
        lock(5, 64, 5);
        after.put("4,64,5", Material.CHEST);
        fire(0, 0, new Cell(5, 64, 5, chest(Chest.Type.RIGHT, BlockFace.NORTH), data(Material.AIR)));
        assertTrue(store.get(key(5, 64, 5)).isEmpty());
        assertEquals(OWNER, store.get(key(4, 64, 5)).orElseThrow().owner());
    }

    @Test
    void givenDoubleChestRemovedAsAWhole_whenTheEditRunsOver_thenNoLockIsLeft() throws Exception {
        lock(4, 64, 5);
        lock(5, 64, 5);
        fire(0, 0, new Cell(4, 64, 5, chest(Chest.Type.LEFT, BlockFace.NORTH), data(Material.AIR)),
                new Cell(5, 64, 5, chest(Chest.Type.RIGHT, BlockFace.NORTH), data(Material.AIR)));
        assertEquals(0, store.size());
    }

    @Test
    void givenRemainingHalfAlreadyLockedByAnother_whenTheOtherHalfIsRemoved_thenItKeepsItsOwnLock() throws Exception {
        lock(4, 64, 5);
        store.put(key(5, 64, 5), new Lock(OTHER, null, null));
        after.put("5,64,5", Material.CHEST);
        fire(0, 0, new Cell(4, 64, 5, chest(Chest.Type.LEFT, BlockFace.NORTH), data(Material.AIR)));
        assertEquals(OTHER, store.get(key(5, 64, 5)).orElseThrow().owner());
        assertEquals(1, store.size());
    }

    @Test
    void givenChunkWithoutLocks_whenItIsEdited_thenNoCellIsRead() throws Exception {
        EditedChunk chunk = mock(EditedChunk.class);
        when(chunk.world()).thenReturn(world);
        when(chunk.chunkX()).thenReturn(7);
        when(chunk.chunkZ()).thenReturn(7);
        harness.fire(new BlocksEditedEvent(writer, chunk));
        verify(chunk, never()).size();
        verify(world, never()).getBlockAt(org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void givenAnUndo_whenTheContainerComesBack_thenTheRemovedLockStaysGone() throws Exception {
        lock(4, 64, 5);
        fire(0, 0, new Cell(4, 64, 5, data(Material.CHEST), data(Material.AIR)));
        fire(0, 0, new Cell(4, 64, 5, data(Material.AIR), data(Material.CHEST)));
        assertTrue(store.get(key(4, 64, 5)).isEmpty());
    }

    @Test
    void givenKeysAfterReload_whenTheStoreIsRead_thenTheChunkIndexIsRebuilt() throws Exception {
        lock(4, 64, 5);
        lock(-17, 3, 40);
        store.close();
        LockStore again = new LockStore(dir.resolve("locks.yml"), AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        assertEquals(List.of(key(4, 64, 5)), again.keysIn(world.getUID(), 0, 0));
        assertEquals(List.of(key(-17, 3, 40)), again.keysIn(world.getUID(), -2, 2));
        assertEquals(new ArrayList<String>(), again.keysIn(world.getUID(), 1, 1));
    }
}
