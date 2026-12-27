package at.esoren.vystormlocks;

import at.esoren.vystormlocks.command.LocksCommands;
import at.esoren.vystormlocks.integration.LocksPlaceholders;
import at.esoren.vystormlocks.locks.LocksFlags;
import at.esoren.vystormlocks.locks.LocksListener;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.menu.LocksMenu;
import at.esoren.vystormlocks.locks.menu.LocksMenuEntries;
import at.esoren.vystormlocks.locks.storage.LockStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderTesting;
import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import Vystorm.vystorm_core._uiMethods.settings.ConfigEditor;
import Vystorm.vystorm_core.commands.CommandSpec;
import Vystorm.vystorm_core.lang.Lang;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every feature has a switch (1.3.0): off stops the feature and answers the one shared message, on behaves as before,
 * an old config.yml gains the new keys, and the placeholders resolve and are empty while their feature is off.
 */
class SwitchesTest {
    private static final List<String> LANGUAGES = List.of("en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el");
    private static final List<String> PLACEHOLDERS = List.of("buddies_count", "locks_count", "locks_total");
    private static final Path CONFIG = Path.of("src/main/resources/config.yml");
    private static final Path OLD = Path.of("src/test/resources/config-1.2.yml");
    private static final UUID OWNER = UUID.randomUUID(), STRANGER = UUID.randomUUID();
    @TempDir Path dir;
    private final World world = mock(World.class);

    // ------------------------------------------------------------------ config, descriptions, old configs

    @Test void givenPackagedConfig_whenRead_thenEverySwitchIsOnAndExplained() {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(CONFIG.toFile());
        for (Feature feature : Feature.values()) {
            assertTrue(config.isBoolean(feature.path), feature.path);
            assertTrue(config.getBoolean(feature.path), feature.path);
            String parent = feature.path.contains(".") ? feature.path.substring(0, feature.path.lastIndexOf('.')) : feature.path;
            assertFalse(config.getComments(feature.path).isEmpty() && config.getComments(parent).isEmpty(), "comment for " + feature.path);
        }
    }

    @Test void givenEveryLanguage_whenRead_thenEverySwitchAndPlaceholderHasADescription() {
        for (String code : LANGUAGES) {
            YamlConfiguration lang = YamlConfiguration.loadConfiguration(new File("src/main/resources/lang/" + code + ".yml"));
            assertFalse(lang.getString("feature-off", "").isBlank(), code);
            assertTrue(lang.getString("feature-needs", "").matches(".*\\{name}.*\\{switch}.*"), code);
            for (Feature feature : Feature.values()) assertFalse(lang.getString(feature.description(), "").isBlank(), code + " " + feature.description());
            for (String key : PLACEHOLDERS) assertFalse(lang.getString("placeholder." + key, "").isBlank(), code + " placeholder." + key);
        }
        assertEquals("<red>This feature is switched off on this server.",
                YamlConfiguration.loadConfiguration(new File("src/main/resources/lang/en.yml")).getString("feature-off"));
    }

    @Test void givenAConfigFrom1_2_whenCoreMergesDefaults_thenEveryNewSwitchIsAddedAndOldValuesStay() throws Exception {
        YamlConfiguration old = YamlConfiguration.loadConfiguration(OLD.toFile());
        assertEquals(Set.of(), Feature.Switches.read(old).off(), "an old config keeps everything on");
        Path data = Files.createDirectories(dir.resolve("VystormLocks"));
        Files.writeString(data.resolve("config.yml"), Files.readString(OLD).replace("\r\n", "\n").replace("passwords: true", "passwords: false"));
        Plugin plugin = mock(Plugin.class);
        when(plugin.getName()).thenReturn("VystormLocks");
        when(plugin.getDataFolder()).thenReturn(data.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.getResource("config.yml")).thenAnswer(call -> Files.newInputStream(CONFIG));
        when(plugin.getConfig()).thenReturn(YamlConfiguration.loadConfiguration(data.resolve("config.yml").toFile()));

        assertTrue(ConfigEditor.mergeDefaults(plugin) >= 6);

        YamlConfiguration merged = YamlConfiguration.loadConfiguration(data.resolve("config.yml").toFile());
        for (Feature feature : Feature.values()) assertTrue(merged.isBoolean(feature.path), feature.path);
        assertEquals(Set.of(Feature.PASSWORDS), Feature.Switches.read(merged).off(), "an existing value is never changed");
        assertTrue(Files.readString(data.resolve("config.yml")).contains("Fire does not burn protected containers"), "comments come along");
    }

    // ------------------------------------------------------------------ protection handlers

    @Test void givenTheThreeNewProtections_whenOnOrOff_thenTheyDenyOrLetItHappen() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin on = plugin(chest);
        BlockBurnEvent burnOn = new BlockBurnEvent(chest, block(Material.FIRE, 5));
        new LocksListener(on).burn(burnOn);
        assertTrue(burnOn.isCancelled(), "on: fire does not burn it, as before");
        EntityChangeBlockEvent witherOn = new EntityChangeBlockEvent(mock(Entity.class), chest, mock(BlockData.class));
        new LocksListener(on).entityChange(witherOn);
        assertTrue(witherOn.isCancelled());

        LocksPlugin off = plugin(chest, Feature.FIRE, Feature.WITHERS);
        BlockBurnEvent burnOff = new BlockBurnEvent(chest, block(Material.FIRE, 5));
        new LocksListener(off).burn(burnOff);
        assertFalse(burnOff.isCancelled(), "fire-protection.enabled off");
        EntityChangeBlockEvent witherOff = new EntityChangeBlockEvent(mock(Entity.class), chest, mock(BlockData.class));
        new LocksListener(off).entityChange(witherOff);
        assertFalse(witherOff.isCancelled(), "wither-protection.enabled off");
        assertFalse(Feature.Switches.without(Feature.LOCKS).on(Feature.PISTONS), "piston protection needs locks.enabled");
    }

    @Test void givenTheMasterSwitchOff_whenAStrangerOpensOrBreaks_thenNothingIsDeniedAndTheLockStays() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest, Feature.LOCKS);
        Player stranger = player(STRANGER);
        PlayerInteractEvent open = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, mock(ItemStack.class), chest, BlockFace.UP, EquipmentSlot.HAND);
        new LocksListener(locks).interact(open);
        assertFalse(open.isCancelled());
        BlockBreakEvent breaking = new BlockBreakEvent(chest, stranger);
        new LocksListener(locks).breaking(breaking);
        assertFalse(breaking.isCancelled());
        assertTrue(storeOf(locks).get(LocksPlugin.key(chest)).isPresent(), "the lock stays saved");

        LocksPlugin on = plugin(chest);
        var lock = storeOf(on).get(LocksPlugin.key(chest)).orElseThrow();
        assertFalse(on.mayOpen(stranger, LocksPlugin.key(chest), lock), "on: a stranger is denied as before");
        assertTrue(on.mayOpen(player(OWNER), LocksPlugin.key(chest), lock));
    }

    @Test void menuPasswordClearIsLiteralAndExplicitRemovalWorks() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest);
        Player owner = player(OWNER);
        assertEquals("password-set", locks.actions().password(owner, chest, "clear").key());
        assertTrue(storeOf(locks).get(LocksPlugin.key(chest)).orElseThrow().matches("clear"));
        assertEquals("password-cleared", locks.actions().password(owner, chest, null).key());
    }

    @Test void savingInAnAreaWithInactiveLocksReportsTheRuleAndKeepsTheLock() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest);
        storeOf(locks).remove(LocksPlugin.key(chest));
        doReturn(false).when(locks).enforced(chest);
        assertEquals("area-inactive", locks.actions().protect(player(OWNER), chest).key());
        assertEquals(OWNER, storeOf(locks).get(LocksPlugin.key(chest)).orElseThrow().owner());
    }

    @Test void denialWithPasswordsOffNamesOnlyTheOwner() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest, Feature.PASSWORDS);
        storeOf(locks).put(LocksPlugin.key(chest), new Lock(OWNER, null, null).withPassword("secret"));
        doReturn("Alex").when(locks).name(OWNER);
        Player stranger = player(STRANGER);
        var open = new PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, mock(ItemStack.class), chest, BlockFace.UP, EquipmentSlot.HAND);
        new LocksListener(locks).interact(open);
        assertTrue(open.isCancelled());
        verify(langOf(locks)).send(stranger, "locked", "owner", "Alex");
    }

    @Test void offWaitsForConfirmationBeforeRemovingTheCapturedLock() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest);
        Player owner = player(OWNER);
        when(owner.getTargetBlockExact(6)).thenReturn(chest);
        when(owner.isOnline()).thenReturn(true);
        when(owner.hasPermission(LocksPlugin.USE)).thenReturn(true);
        when(owner.getWorld()).thenReturn(world);
        when(chest.getLocation()).thenAnswer(call -> new Location(world, 4, 64, -7));
        when(owner.getLocation()).thenReturn(new Location(world, 4, 64, -7));
        doReturn("Alex").when(locks).name(OWNER);
        var dialogs = ((API) field(locks, "core")).dialogs();
        locks.actions().unprotect(owner);
        var yes = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        var cancel = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(dialogs).confirm(eq(locks.host()), eq(owner), any(), any(), yes.capture(), cancel.capture(), any());
        cancel.getValue().run();
        assertTrue(storeOf(locks).get(LocksPlugin.key(chest)).isPresent());
        yes.getValue().run();
        assertTrue(storeOf(locks).get(LocksPlugin.key(chest)).isEmpty());
    }

    @Test void missingPasswordPromptsWithoutChangingStoredPassword() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest);
        Player owner = player(OWNER);
        when(owner.getTargetBlockExact(6)).thenReturn(chest);
        LocksMenu menu = mock(LocksMenu.class);
        var f = LocksPlugin.class.getDeclaredField("menu");
        f.setAccessible(true);
        f.set(locks, menu);
        locks.actions().password(owner, chest, "secret");
        locks.actions().password(owner, (String) null);
        String arg = LocksPlugin.key(chest);
        verify(menu).prompt(eq(owner), eq("menu.password"), eq("menu.password-hint"), anyString(), any(), eq(arg));
        locks.actions().password(owner, "-");
        assertTrue(storeOf(locks).get(LocksPlugin.key(chest)).orElseThrow().matches("secret"));
        locks.actions().password(owner, "clear");
        assertFalse(storeOf(locks).get(LocksPlugin.key(chest)).orElseThrow().hasPassword());
    }

    @Test void offlineBuddyNoticeIsDeliveredOnceAndCancelledByRevocation() throws Exception {
        var locks = plugin(block(Material.CHEST, 3));
        var store = storeOf(locks);
        Player buddy = player(STRANGER);
        var event = mock(org.bukkit.event.player.PlayerJoinEvent.class);
        when(event.getPlayer()).thenReturn(buddy);
        doReturn("Owner").when(locks).name(OWNER);
        store.addBuddy(OWNER, STRANGER);
        new LocksListener(locks).joined(event);
        new LocksListener(locks).joined(event);
        verify(langOf(locks)).send(buddy, "buddy-added-you", "player", "Owner");
        store.removeBuddy(OWNER, STRANGER);
        store.addBuddy(OWNER, STRANGER);
        store.removeBuddy(OWNER, STRANGER);
        new LocksListener(locks).joined(event);
        verify(langOf(locks)).send(buddy, "buddy-added-you", "player", "Owner");
    }

    @Test void timedPasswordAccessSurvivesDisconnectUntilTheOwnerChangesThePassword() throws Exception {
        var chest = block(Material.CHEST, 3);
        var locks = plugin(chest);
        var store = storeOf(locks);
        String key = LocksPlugin.key(chest);
        var visitor = player(STRANGER);
        var owner = player(OWNER);
        store.put(key, new Lock(OWNER, null, null, 5, Set.of()).withPassword("acorn"));
        assertEquals("remembered", locks.actions().unlock(visitor, chest, "acorn").key());
        var quit = mock(org.bukkit.event.player.PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(visitor);
        new LocksListener(locks).quit(quit);
        assertTrue(locks.mayOpen(visitor, key, store.get(key).orElseThrow()));
        locks.actions().password(owner, chest, "other");
        assertFalse(locks.mayOpen(visitor, key, store.get(key).orElseThrow()));
    }

    @Test void tutorialUsesOnlyEnabledPages() throws Exception {
        var locks = plugin(block(Material.CHEST, 3), Feature.AUTO_PROTECT, Feature.PASSWORDS);
        try (var in = locks.tutorial(getClass().getResourceAsStream("/tutorial_en.yml"))) {
            var yaml = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(List.of("MANUAL", "BUDDIES"), yaml.getMapList("pages").stream().map(p -> p.get("feature")).toList());
        }
    }

    @Test void listedOnlySwitchCanKeepExistingLocksOnExcludedMaterials() throws Exception {
        var barrel = block(Material.BARREL, 3);
        assertFalse(plugin(barrel).protectable(barrel));
        assertTrue(plugin(barrel, Feature.LISTED_ONLY).protectable(barrel));
    }

    @Test void commandHintsReadTheViewersSubcommandAndArgument() throws Exception {
        var locks = plugin(block(Material.CHEST, 3));
        var owner = player(OWNER);
        var lang = langOf(locks);
        when(lang.plain(owner, "commands.vlock.sub.unlock.name")).thenReturn("entsperren");
        when(lang.plain(owner, "commands.vlock.sub.unlock.args.password")).thenReturn("PASSWORT");
        assertEquals("/vlock entsperren PASSWORT", locks.hint(owner, "vlock", "unlock", "password"));
    }

    @Test void bareBuddyCommandOpensControlsAndListKeepsItsChatOutput() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin locks = plugin(chest, Feature.MANUAL);
        Player viewer = player(OWNER);
        var ctx = mock(Vystorm.vystorm_core.commands.CommandContext.class);
        when(ctx.player()).thenReturn(viewer);
        var tree = LocksCommands.chestbuddy(locks);
        tree.handler().execute(ctx);
        verify(locks).openBuddies(viewer);
        tree.children().get("list").handler().execute(ctx);
        verify(langOf(locks)).send(viewer, "buddy-none", "command", "/chestbuddy add PLAYER");
        locks.openMenu(viewer);
        verify(langOf(locks), times(2)).send(viewer, "menu.unavailable", "commands", "/vlock password PASSWORD · /chestbuddy list");
    }

    @Test void buddyCommandSuggestionsExcludeViewerAndExistingBuddies() throws Exception {
        LocksPlugin locks = plugin(block(Material.CHEST, 4));
        storeOf(locks).addBuddy(OWNER, STRANGER);
        Player viewer = player(OWNER), friend = player(STRANGER), candidate = player(UUID.randomUUID());
        when(candidate.getName()).thenReturn("Alice");
        when(viewer.canSee(any(Player.class))).thenReturn(true);
        var ctx = mock(Vystorm.vystorm_core.commands.CommandContext.class);
        when(ctx.player()).thenReturn(viewer);
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class)) {
            bukkit.when(org.bukkit.Bukkit::getOnlinePlayers).thenReturn(List.of(viewer, friend, candidate));
            var arg = LocksCommands.chestbuddy(locks).children().get("add").args().getFirst();
            assertEquals(List.of("Alice"), arg.suggester().suggest(ctx, "aL"));
        }
    }

    @Test void playerMenuConfirmsScopeBeforeCallingAddBuddy() {
        API core = mock(API.class, RETURNS_DEEP_STUBS);
        LocksPlugin locks = mock(LocksPlugin.class, RETURNS_DEEP_STUBS);
        Player viewer = player(OWNER), target = player(STRANGER);
        when(target.getName()).thenReturn("Alex");
        when(viewer.hasPermission(LocksPlugin.USE)).thenReturn(true);
        Lang lang = mock(Lang.class);
        when(lang.plain(viewer, "menu.entry-add-lore", "player", "Alex")).thenReturn("Alex may open all your protected containers");
        LocksMenuEntries.confirmAdd(locks, core, lang, viewer, target);
        var yes = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(core.dialogs()).confirm(any(), eq(viewer), any(), eq("Alex may open all your protected containers"), yes.capture(), any(), any());
        verify(locks.sharing(), never()).addBuddy(any(), any(), any());
        yes.getValue().run();
        verify(locks.sharing()).addBuddy(viewer, STRANGER, "Alex");
    }

    private static Object field(LocksPlugin locks, String name) throws Exception {
        var field = LocksPlugin.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(locks);
    }

    // ------------------------------------------------------------------ commands

    @Test void givenASwitchOff_whenItsCommandRuns_thenTheSharedMessageOrTheNeededSwitchAnswers() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin noManual = plugin(chest, Feature.MANUAL);
        Player player = player(OWNER);
        noManual.actions().protect(player);
        verify(langOf(noManual)).send(player, "feature-off");
        LocksPlugin noBuddies = plugin(chest, Feature.BUDDIES);
        noBuddies.sharing().buddyList(player);
        verify(langOf(noBuddies)).send(player, "feature-off");
        LocksPlugin master = plugin(chest, Feature.LOCKS);
        when(langOf(master).plain(player, Feature.LOCKS.label())).thenReturn("Container locks");
        master.actions().password(player, "secret");
        verify(langOf(master)).send(player, "feature-needs", "switch", "locks.enabled", "name", "Container locks");
    }

    @Test void givenASwitchOff_whenTheCommandTreesAreAsked_thenItsCommandsAreHiddenAndReturnWhenItIsOnAgain() throws Exception {
        Block chest = block(Material.CHEST, 4);
        LocksPlugin plugin = plugin(chest);
        CommandSpec vlock = LocksCommands.vlock(plugin), chestbuddy = LocksCommands.chestbuddy(plugin);
        assertTrue(vlock.visibleTo(null));
        for (CommandSpec child : vlock.children().values()) assertTrue(child.visibleTo(null), child.name());
        assertTrue(chestbuddy.visibleTo(null));
        switches(plugin, Feature.PASSWORDS, Feature.BUDDIES);
        assertFalse(vlock.children().get("password").visibleTo(null));
        assertFalse(vlock.children().get("unlock").visibleTo(null));
        assertTrue(vlock.children().get("on").visibleTo(null));
        assertFalse(chestbuddy.visibleTo(null));
        switches(plugin, Feature.LOCKS);
        assertFalse(vlock.visibleTo(null));
        switches(plugin);
        assertTrue(vlock.visibleTo(null), "on again");
        assertTrue(chestbuddy.visibleTo(null));
        for (CommandSpec child : vlock.children().values()) assertTrue(child.visibleTo(null), "on again: " + child.name());
    }

    @Test void givenASwitchChangedByAReload_whenTheSettingsLoad_thenCommandListsAreRefreshedWithoutRegisteringAgain() throws Exception {
        LocksPlugin plugin = plugin(block(Material.CHEST, 4));
        API core = mock(API.class);
        Vystorm.vystorm_core._uiMethods.commands.CommandInterface commands = mock(Vystorm.vystorm_core._uiMethods.commands.CommandInterface.class);
        when(core.command()).thenReturn(commands);
        YamlConfiguration config = new YamlConfiguration();
        config.set(Feature.BUDDIES.path, false);
        doReturn(config).when(plugin).getConfig();
        doNothing().when(plugin).reloadConfig();
        doReturn(true).when(plugin).readConfig(); // config.yml parsed
        for (var entry : Map.of("core", core, "commandSwitches", Feature.Switches.without()).entrySet()) {
            Field field = LocksPlugin.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        plugin.loadSettings();
        verify(commands, times(1)).refresh();
        plugin.loadSettings();
        verify(commands, times(1)).refresh();
        verify(commands, never()).register(any(), any(), any());
        verify(core).registerTutorial(plugin.host());
        var gui = mock(Vystorm.vystorm_core._uiMethods.autoGui.GuiInteface.class);
        when(core.gui()).thenReturn(gui);
        config.set(Feature.TUTORIAL.path, false);
        plugin.loadSettings();
        verify(gui).unregisterMenu(plugin.host(), "tutorial");
        config.set(Feature.TUTORIAL.path, true);
        plugin.loadSettings();
        verify(core, times(2)).registerTutorial(plugin.host());
    }

    private static void switches(LocksPlugin plugin, Feature... off) throws Exception {
        Field field = LocksPlugin.class.getDeclaredField("switches");
        field.setAccessible(true);
        field.set(plugin, Feature.Switches.without(off));
    }

    // ------------------------------------------------------------------ placeholders

    @Test void givenTheNamespace_whenResolved_thenValuesAndEmptyWhileOff() throws Exception {
        LockStore store = new LockStore(dir.resolve("p.yml"), AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        OfflinePlayer viewer = PlaceholderTesting.viewer("Steve");
        store.put("a", new Lock(viewer.getUniqueId(), null, null));
        store.put("b", new Lock(viewer.getUniqueId(), null, null));
        store.put("c", new Lock(STRANGER, null, null));
        store.addBuddy(viewer.getUniqueId(), STRANGER);
        Set<Feature> off = EnumSet.noneOf(Feature.class);
        PlaceholderTesting testing = PlaceholderTesting.detached();
        LocksPlaceholders.register(testing.placeholders(), PlaceholderTesting.plugin("VystormLocks"), new LocksPlaceholders.Source() {
            @Override public boolean on(Feature feature) { return !off.contains(feature) && (feature == Feature.LOCKS || !off.contains(Feature.LOCKS)); }
            @Override public LockStore store() { return store; }
        }, key -> key);
        assertEquals("2", testing.resolve(viewer, "%vystorm_locks_locks_count%"));
        assertEquals("1", testing.resolve(viewer, "{locks:buddies_count}"));
        assertEquals("3", testing.resolve(null, "%vystorm_locks_locks_total%"));
        off.add(Feature.BUDDIES);
        assertEquals("", testing.resolve(viewer, "%vystorm_locks_buddies_count%"));
        off.add(Feature.LOCKS);
        assertEquals("", testing.resolve(null, "%vystorm_locks_locks_total%"));
    }

    // ------------------------------------------------------------------ helpers

    private Block block(Material type, int x) {
        when(world.getUID()).thenReturn(new UUID(1, 2));
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(64);
        when(block.getZ()).thenReturn(-7);
        when(block.getLocation()).thenReturn(new Location(null, x, 64, -7));
        when(block.getBlockData()).thenReturn(mock(BlockData.class));
        return block;
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission(anyString())).thenReturn(false);
        return player;
    }

    /** A plugin object without a server; the chest is locked by OWNER. */
    private LocksPlugin plugin(Block chest, Feature... off) throws Exception {
        LockStore store = new LockStore(dir.resolve(UUID.randomUUID() + ".yml"), AtomicFilesInterface.DEFAULT::write, Vystorm.vystorm_core.config.YamlFilesInterface.DEFAULT);
        store.put(LocksPlugin.key(chest), new Lock(OWNER, null, null));
        LocksPlugin locks = mock(LocksPlugin.class, withSettings().useConstructor(mock(org.bukkit.plugin.java.JavaPlugin.class)).defaultAnswer(CALLS_REAL_METHODS));
        for (var entry : Map.of("flags", LocksFlags.NONE, "store", store, "lang", mock(Lang.class), "core", mock(API.class, RETURNS_DEEP_STUBS),
                "patterns", Patterns.of(List.of("CHEST")),
                "switches", Feature.Switches.without(off)).entrySet()) {
            Field field = LocksPlugin.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(locks, entry.getValue());
        }
        doReturn(new YamlConfiguration()).when(locks).getConfig();
        return locks;
    }

    private static Lang langOf(LocksPlugin plugin) throws Exception {
        Field field = LocksPlugin.class.getDeclaredField("lang");
        field.setAccessible(true);
        return (Lang) field.get(plugin);
    }

    private static LockStore storeOf(LocksPlugin plugin) throws Exception {
        Field field = LocksPlugin.class.getDeclaredField("store");
        field.setAccessible(true);
        return (LockStore) field.get(plugin);
    }
}
