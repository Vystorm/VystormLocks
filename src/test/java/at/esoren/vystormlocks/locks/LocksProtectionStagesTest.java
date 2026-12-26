package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.storage.LockStorage;
import at.esoren.vystormlocks.locks.storage.LockStore;
import at.esoren.vystormlocks.locks.storage.LockYaml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStageTesting;
import Vystorm.vystorm_core.lang.Lang;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The remaining protection handlers of Locks (opening, pistons, entities, fire, explosions, hoppers), called by
 * Vystorm Core's real stage dispatcher together with the handlers of a second plugin: what a lock denies never
 * reaches an ADJUST, ACT or OBSERVE handler. Runs on any thread with isolated fixtures.
 */
class LocksProtectionStagesTest {
    private static final UUID OWNER = UUID.randomUUID(), STRANGER = UUID.randomUUID();
    @TempDir Path dir;
    private final List<String> calls = new ArrayList<>();
    private final Plugin feature = EventStageTesting.plugin("AFeaturePlugin");
    private final World world = mock(World.class);
    private EventStageTesting stages;
    private final LocksFlags flags = mock(LocksFlags.class, CALLS_REAL_METHODS);
    private LocksPlugin locks;
    private LockStore store;
    private Lang lang;
    private Block chest;

    @BeforeEach
    void setUp() throws Exception {
        store = new LockStore(dir.resolve("locks.yml"), AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        lang = mock(Lang.class);
        locks = mock(LocksPlugin.class, org.mockito.Mockito.withSettings().useConstructor((Object) null).defaultAnswer(CALLS_REAL_METHODS));
        API api = mock(API.class, RETURNS_DEEP_STUBS);
        when(api.compat().inventory()).thenReturn(Vystorm.vystorm_core.compat.InventoryCompatInterface.DEFAULT);
        for (var entry : Map.of("flags", flags, "store", store, "lang", lang, "core", api,
                "patterns", Patterns.of(List.of("CHEST", "CHISELED_BOOKSHELF"))).entrySet()) {
            Field field = LocksPlugin.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(locks, entry.getValue());
        }
        var host = mock(org.bukkit.plugin.java.JavaPlugin.class);
        org.mockito.Mockito.when(host.getName()).thenReturn("VystormLocks");
        org.mockito.Mockito.when(host.isEnabled()).thenReturn(true);
        org.mockito.Mockito.doReturn(host).when(locks).host();
        doReturn("Owner").when(locks).name(any());
        doReturn(new YamlConfiguration()).when(locks).getConfig();
        when(world.getUID()).thenReturn(UUID.randomUUID());
        chest = block(Material.CHEST, 4);
        store.put(LocksPlugin.key(chest), new Lock(OWNER, null, null));
        org.mockito.Mockito.doNothing().when(locks).afterWorldChange(any(), any());
        stages = EventStageTesting.detached();
    }

    private Block block(Material type, int x) {
        return block(type, x, 64, -7);
    }

    private Block block(Material type, int x, int y, int z) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getLocation()).thenReturn(new Location(null, x, y, z));
        when(block.getBlockData()).thenReturn(mock(BlockData.class));
        return block;
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    /** A second plugin that registers first and sorts first by name: only the stage puts Locks ahead of it. */
    private <E extends Event> void aFeaturePluginHandles(Class<E> type) {
        for (EventStage stage : List.of(EventStage.ADJUST, EventStage.ACT, EventStage.OBSERVE))
            stages.handle(feature, type, stage, event -> calls.add(stage.name()));
        new LocksListener(locks).handleProtectionEvents(stages.stages());
    }

    private PlayerInteractEvent opening(Player player) {
        return new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, mock(ItemStack.class), chest, BlockFace.UP, EquipmentSlot.HAND);
    }

    @Test
    void deniedContainerLocksLetsAStrangerOpenTheChest() {
        aFeaturePluginHandles(PlayerInteractEvent.class);
        Player stranger = player(STRANGER);
        doReturn(false).when(flags).containerLocks(stranger, chest);

        assertFalse(stages.fire(opening(stranger)).isCancelled());
        assertEquals(List.of("ADJUST", "ACT", "OBSERVE"), calls);
        assertTrue(store.get(LocksPlugin.key(chest)).isPresent());
        org.mockito.Mockito.verifyNoInteractions(lang);
    }

    @Test
    void legacyLocksSuppliedAfterEmptyFirstBootProtectTheProofBlocks() throws Exception {
        Path file = dir.resolve("proof/locks.yml");
        java.nio.file.Files.createDirectories(file.getParent());
        LockStorage.open(file, LockYaml::saveYaml, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).close();
        StringBuilder yaml = new StringBuilder("locks:\n");
        for (int z : List.of(600, 630)) {
            for (int x : List.of(600, 610, 620, 630, 640)) {
                yaml.append("  ").append(world.getUID()).append('|').append(x)
                        .append(x == 640 ? "|-59|" : "|-60|").append(z)
                        .append(":\n    owner: ").append(OWNER).append('\n');
            }
        }
        java.nio.file.Files.writeString(file, yaml.append("buddies: {}\n"));
        Field field = LocksPlugin.class.getDeclaredField("store");
        field.setAccessible(true);
        field.set(locks, LockStorage.open(file, LockYaml::saveYaml, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT));
        new LocksListener(locks).handleProtectionEvents(stages.stages());

        Block tntChest = block(Material.CHEST, 600, -60, 600), tntControl = block(Material.CHEST, 600, -60, 604);
        var tnt = new EntityExplodeEvent(mock(org.bukkit.entity.TNTPrimed.class), tntChest.getLocation(),
                new ArrayList<>(List.of(tntChest, tntControl)), 1f, ExplosionResult.DESTROY);
        assertEquals(List.of(tntControl), stages.fire(tnt).blockList());
        Block blastChest = block(Material.CHEST, 610, -60, 600), blastControl = block(Material.CHEST, 610, -60, 604);
        var blast = new BlockExplodeEvent(blastControl, mock(org.bukkit.block.BlockState.class),
                new ArrayList<>(List.of(blastChest, blastControl)), 1f, ExplosionResult.DESTROY);
        assertEquals(List.of(blastControl), stages.fire(blast).blockList());
        for (int z : List.of(600, 604)) {
            boolean locked = z == 600;
            Block shelf = block(Material.CHISELED_BOOKSHELF, 620, -60, z);
            assertEquals(locked, stages.fire(new BlockBurnEvent(shelf, block(Material.FIRE, 621))).isCancelled());
            Block witherChest = block(Material.CHEST, 630, -60, z);
            assertEquals(locked, stages.fire(new EntityChangeBlockEvent(mock(org.bukkit.entity.Wither.class),
                    witherChest, mock(BlockData.class))).isCancelled());
            Block source = block(Material.CHEST, 640, -59, z), hopper = block(Material.HOPPER, 640, -60, z);
            assertEquals(locked, stages.fire(new InventoryMoveItemEvent(inventoryAt(source), mock(ItemStack.class),
                    inventoryAt(hopper), false)).isCancelled());
        }
    }

    @Test
    void tabDamagedMigrationLetsPlayerProtectChestAndExplosionDestroyControl() throws Exception {
        Path file = dir.resolve("proof/locks.yml");
        java.nio.file.Files.createDirectories(file.getParent());
        String original = "locks:\n  00000000-0000-0000-0000-000000000000|100|-60|100:\n"
                + "    owner: 00000000-0000-0000-0000-0000000000aa\n\tproof-broken: tab-indented line\nbuddies: {}\n";
        java.nio.file.Files.writeString(file, original);
        LockStore migrated = LockStorage.open(file, AtomicFilesInterface.DEFAULT::write, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        Field field = LocksPlugin.class.getDeclaredField("store");
        field.setAccessible(true);
        field.set(locks, migrated);
        assertTrue(locks.actions().protect(player(OWNER), chest).ok());
        Block control = block(Material.CHEST, 7);
        new LocksListener(locks).handleProtectionEvents(stages.stages());
        EntityExplodeEvent event = stages.fire(new EntityExplodeEvent(mock(Entity.class), new Location(null, 0, 64, 0),
                new ArrayList<>(List.of(chest, control)), 1f, ExplosionResult.DESTROY));
        assertEquals(List.of(control), event.blockList());
        assertEquals(original, java.nio.file.Files.readString(file));
    }

    @Test
    void damagedRegionProtectsBothHalvesAcrossBoundaryAndLeavesControlAlone() throws Exception {
        Path file = dir.resolve("split/locks.yml");
        Block damaged = block(Material.CHEST, -1), joined = block(Material.CHEST, 0), control = block(Material.CHEST, 1);
        LockStorage.open(file, LockYaml::saveYaml, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT).put(LocksPlugin.key(damaged), new Lock(OWNER, null, null));
        Path part = file.resolveSibling("parts").resolve(world.getUID().toString()).resolve("r.-1.-1.yml");
        java.nio.file.Files.writeString(part, "[");
        java.nio.file.Files.delete(Path.of(part + ".last-good"));
        Field field = LocksPlugin.class.getDeclaredField("store");
        field.setAccessible(true);
        field.set(locks, LockStorage.open(file, LockYaml::saveYaml, null, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT));

        var joinedState = mock(org.bukkit.block.Chest.class);
        var partnerState = mock(org.bukkit.block.Chest.class);
        var inventory = mock(Inventory.class);
        var pair = mock(org.bukkit.block.DoubleChest.class);
        Field core = LocksPlugin.class.getDeclaredField("core");
        core.setAccessible(true);
        when(((API) core.get(locks)).compat().platform().getState(joined, false)).thenReturn(joinedState);
        when(joinedState.getInventory()).thenReturn(inventory);
        when(inventory.getHolder()).thenReturn(pair);
        when(pair.getLeftSide()).thenReturn(partnerState);
        Location partnerLocation = damaged.getLocation();
        when(partnerState.getLocation()).thenReturn(partnerLocation);
        when(partnerState.getBlock()).thenReturn(damaged);

        Player stranger = player(STRANGER);
        var open = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, null, joined, BlockFace.UP);
        new LocksListener(locks).interact(open);
        assertTrue(open.isCancelled());
        var breaking = new org.bukkit.event.block.BlockBreakEvent(joined, stranger);
        new LocksListener(locks).breaking(breaking);
        assertTrue(breaking.isCancelled());
        var place = mock(org.bukkit.event.block.BlockPlaceEvent.class);
        when(place.getBlockPlaced()).thenReturn(joined);
        when(place.getPlayer()).thenReturn(stranger);
        new LocksListener(locks).place(place);
        verify(place).setCancelled(true);
        var hopper = new InventoryMoveItemEvent(inventoryAt(control), mock(ItemStack.class), inventoryAt(joined), true);
        new LocksListener(locks).hopper(hopper);
        assertTrue(hopper.isCancelled());
        var blast = new EntityExplodeEvent(mock(Entity.class), new Location(null, 0, 64, 0),
                new ArrayList<>(List.of(damaged, joined, control)), 1f, ExplosionResult.DESTROY);
        new LocksListener(locks).entityExplode(blast);
        assertEquals(List.of(control), blast.blockList());
    }

    @Test
    void explosionChecksWorldProtectionAtEachLockedContainer() throws Exception {
        Block exposed = block(Material.CHEST, 12);
        store.put(LocksPlugin.key(exposed), new Lock(OWNER, null, null));
        doReturn(false).when(flags).worldProtection(exposed);
        new LocksListener(locks).handleProtectionEvents(stages.stages());

        EntityExplodeEvent event = stages.fire(new EntityExplodeEvent(mock(Entity.class), new Location(null, 0, 64, 0),
                new ArrayList<>(List.of(exposed, chest)), 1f, ExplosionResult.DESTROY));

        assertEquals(List.of(exposed), event.blockList());
    }

    @Test
    void givenLockedChest_whenAStrangerOpensIt_thenNoLaterStageSeesTheClick() {
        aFeaturePluginHandles(PlayerInteractEvent.class);
        Player stranger = player(STRANGER);

        PlayerInteractEvent event = stages.fire(opening(stranger));

        assertTrue(event.isCancelled());
        assertEquals(List.of(), calls);
        assertTrue(stages.fire(opening(stranger)).isCancelled());
        verify(lang).send(stranger, "locked", "owner", "Owner");
    }

    @Test
    void givenLockedChest_whenTheOwnerOpensIt_thenTheLaterStagesRun() {
        aFeaturePluginHandles(PlayerInteractEvent.class);

        PlayerInteractEvent event = stages.fire(opening(player(OWNER)));

        assertFalse(event.isCancelled());
        assertEquals(List.of("ADJUST", "ACT", "OBSERVE"), calls);
    }

    @Test
    void givenLockedChest_whenTheClickArrivesAlreadyDenied_thenLocksStaysSilent() {
        aFeaturePluginHandles(PlayerInteractEvent.class);
        Player stranger = player(STRANGER);
        PlayerInteractEvent event = opening(stranger);
        event.setUseInteractedBlock(Event.Result.DENY);

        stages.fire(event);

        verify(lang, never()).send(any(Player.class), any(String.class), any(), any());
        assertEquals(List.of(), calls);
    }

    @Test
    void givenLockedChest_whenAPistonWouldMoveIt_thenNoLaterStageSeesThePiston() {
        aFeaturePluginHandles(BlockPistonExtendEvent.class);
        aFeaturePluginRetracts();

        assertTrue(stages.fire(new BlockPistonExtendEvent(block(Material.PISTON, 3), List.of(chest), BlockFace.EAST)).isCancelled());
        assertTrue(stages.fire(new BlockPistonRetractEvent(block(Material.STICKY_PISTON, 2), List.of(block(Material.STONE, 3), chest), BlockFace.WEST)).isCancelled());
        assertEquals(List.of(), calls);

        assertFalse(stages.fire(new BlockPistonExtendEvent(block(Material.PISTON, 8), List.of(block(Material.STONE, 9)), BlockFace.EAST)).isCancelled());
        assertEquals(List.of("ADJUST", "ACT", "OBSERVE"), calls);
    }

    private void aFeaturePluginRetracts() {
        for (EventStage stage : List.of(EventStage.ADJUST, EventStage.ACT, EventStage.OBSERVE))
            stages.handle(feature, BlockPistonRetractEvent.class, stage, event -> calls.add("retract " + stage.name()));
    }

    @Test
    void givenLockedChest_whenAnEntityOrFireWouldDestroyIt_thenNoLaterStageSeesIt() {
        aFeaturePluginHandles(EntityChangeBlockEvent.class);
        for (EventStage stage : List.of(EventStage.ADJUST, EventStage.ACT, EventStage.OBSERVE))
            stages.handle(feature, BlockBurnEvent.class, stage, event -> calls.add("burn " + stage.name()));

        assertTrue(stages.fire(new EntityChangeBlockEvent(mock(Entity.class), chest, mock(BlockData.class))).isCancelled());
        assertTrue(stages.fire(new BlockBurnEvent(chest, block(Material.FIRE, 5))).isCancelled());
        assertEquals(List.of(), calls);
    }

    @Test
    void givenLockedChest_whenSomethingExplodes_thenLaterStagesGetTheListWithoutIt() {
        Block stone = block(Material.STONE, 9), freeChest = block(Material.CHEST, 12);
        stages.handle(feature, EntityExplodeEvent.class, EventStage.ADJUST, event -> calls.add("entity explosion with " + event.blockList().size() + " blocks, locked chest in it: " + event.blockList().contains(chest)));
        stages.handle(feature, BlockExplodeEvent.class, EventStage.OBSERVE, event -> calls.add("block explosion with " + event.blockList().size() + " blocks, locked chest in it: " + event.blockList().contains(chest)));
        new LocksListener(locks).handleProtectionEvents(stages.stages());

        EntityExplodeEvent byEntity = stages.fire(new EntityExplodeEvent(mock(Entity.class), new Location(null, 0, 64, 0),
                new ArrayList<>(List.of(stone, chest, freeChest)), 1f, ExplosionResult.DESTROY));
        BlockExplodeEvent byBlock = stages.fire(new BlockExplodeEvent(block(Material.RESPAWN_ANCHOR, 20), mock(org.bukkit.block.BlockState.class),
                new ArrayList<>(List.of(chest, stone)), 1f, ExplosionResult.DESTROY));

        assertFalse(byEntity.isCancelled());
        assertEquals(List.of(stone, freeChest), byEntity.blockList());
        assertEquals(List.of(stone), byBlock.blockList());
        assertEquals(List.of("entity explosion with 2 blocks, locked chest in it: false", "block explosion with 1 blocks, locked chest in it: false"), calls);
    }

    @Test
    void givenExplosionProtectionSwitchedOff_whenSomethingExplodes_thenTheLockedChestStaysInTheList() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("explosion-protection", false);
        doReturn(config).when(locks).getConfig();
        new LocksListener(locks).handleProtectionEvents(stages.stages());

        EntityExplodeEvent event = stages.fire(new EntityExplodeEvent(mock(Entity.class), new Location(null, 0, 64, 0),
                new ArrayList<>(List.of(chest)), 1f, ExplosionResult.DESTROY));

        assertEquals(List.of(chest), event.blockList());
    }

    @Test void sneakPlacementKeepsTheOriginalHeldItemDecision() {
        var player = player(STRANGER);
        when(player.isSneaking()).thenReturn(true);
        var event = mock(PlayerInteractEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(chest);
        var item = mock(ItemStack.class);
        var material = mock(Material.class);
        when(material.isBlock()).thenReturn(true);
        when(item.getType()).thenReturn(material);
        when(event.getItem()).thenReturn(item);
        new LocksListener(locks).interact(event);
        verify(event).setUseInteractedBlock(Event.Result.DENY);
        verify(event, never()).setUseItemInHand(any());
        verify(event, never()).setCancelled(true);
    }

    @Test void staffBypassHistoryIncludesActorAndLocation() throws Exception {
        Player operator = player(STRANGER);
        when(operator.hasPermission(LocksPlugin.BYPASS)).thenReturn(true);
        new LocksListener(locks).interact(opening(operator));
        var rows = store.history.find("bypass-open");
        assertEquals(1, rows.size());
        assertTrue(rows.getFirst().contains(STRANGER.toString()));
        assertTrue(rows.getFirst().contains(LocksPlugin.key(chest)));
    }

    @Test void openViewClosesAfterBuddyRemovalUnlessAnotherGrantStillApplies() throws Exception {
        Player player = mock(Player.class, RETURNS_DEEP_STUBS);
        when(player.getUniqueId()).thenReturn(STRANGER);
        var container = mock(org.bukkit.block.Chest.class);
        when(container.getBlock()).thenReturn(chest);
        when(player.getOpenInventory().getTopInventory().getHolder()).thenReturn(container);
        store.addBuddy(OWNER, STRANGER);
        locks.sessions().recheckViewer(player);
        verify(player, never()).closeInventory();
        store.removeBuddy(OWNER, STRANGER);
        locks.sessions().recheckViewer(player);
        verify(player).closeInventory();
    }

    @Test void hopperCanPushOnlyIntoItsConfiguredPublicOutput() throws Exception {
        Block hopper = block(Material.HOPPER, 13);
        doReturn(true).when(locks).protectable(hopper);
        store.put(LocksPlugin.key(hopper), new Lock(OWNER, null, null));
        Block output = block(Material.CHEST, 14);
        var facing = mock(org.bukkit.block.data.Directional.class);
        when(facing.getFacing()).thenReturn(BlockFace.EAST);
        when(hopper.getBlockData()).thenReturn(facing);
        when(hopper.getRelative(BlockFace.EAST)).thenReturn(output);
        Inventory source = inventoryAt(hopper), destination = inventoryAt(output);
        var push = new InventoryMoveItemEvent(source, mock(ItemStack.class), destination, true);
        new LocksListener(locks).hopper(push);
        assertFalse(push.isCancelled());
        var pull = new InventoryMoveItemEvent(source, mock(ItemStack.class), destination, false);
        new LocksListener(locks).hopper(pull);
        assertTrue(pull.isCancelled());
    }

    @Test void observedDamageRemovesOnlyAStillMatchingDestroyedLock() {
        var task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        new LocksListener(locks).observeDamage(List.of(chest));
        verify(locks).afterWorldChange(any(), task.capture());
        when(world.isChunkLoaded(0, -1)).thenReturn(true);
        task.getValue().run();
        assertTrue(store.get(LocksPlugin.key(chest)).isPresent());
        when(chest.getType()).thenReturn(Material.AIR);
        task.getValue().run();
        assertTrue(store.get(LocksPlugin.key(chest)).isEmpty());
    }

    private Inventory inventoryAt(Block block) {
        Location location = mock(Location.class);
        when(location.getBlock()).thenReturn(block);
        Inventory inventory = mock(Inventory.class);
        when(inventory.getLocation()).thenReturn(location);
        return inventory;
    }

    @Test
    void givenLockedChest_whenAHopperPullsFromIt_thenNoLaterStageSeesTheTransfer() throws Exception {
        aFeaturePluginHandles(InventoryMoveItemEvent.class);
        Block hopper = block(Material.HOPPER, 30), ownChest = block(Material.CHEST, 31);

        assertTrue(stages.fire(new InventoryMoveItemEvent(inventoryAt(chest), mock(ItemStack.class), inventoryAt(hopper), false)).isCancelled());
        assertEquals(List.of(), calls);

        // into a container of the same owner the items may flow
        store.put(LocksPlugin.key(ownChest), new Lock(OWNER, null, null));
        assertFalse(stages.fire(new InventoryMoveItemEvent(inventoryAt(chest), mock(ItemStack.class), inventoryAt(ownChest), true)).isCancelled());
        assertEquals(List.of("ADJUST", "ACT", "OBSERVE"), calls);
    }
}
