package at.esoren.vystormlocks.locks.menu;

import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.BlockKeys;
import at.esoren.vystormlocks.locks.storage.LockStore;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.panel.PanelAction;
import Vystorm.vystorm_core.panel.PanelTesting;
import Vystorm.vystorm_core.panel.Result;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Exercises locks menu on any thread with isolated fixtures. */
class LocksMenuTest {
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-00000000a1e7");

    private static final LocksMenu.Actions NONE = new LocksMenu.Actions() {
        @Override public Result protect(PanelAction a) { return Result.ok(); }
        @Override public Result unprotect(PanelAction a) { return Result.ok(); }
        @Override public Result password(PanelAction a, String value) { return Result.ok(); }
        @Override public Result clearPassword(PanelAction a) { return Result.ok(); }
        @Override public Result unlock(PanelAction a, String value) { return Result.ok(); }
        @Override public Result addBuddy(PanelAction a) { return Result.ok(); }
        @Override public Result removeBuddy(PanelAction a, LocksMenu.Buddy buddy) { return Result.ok(); }
    };

    private static List<String> ids(LocksMenu.View view) {
        JsonObject doc = PanelTesting.render(LocksMenu.build(view, key -> key, (key, placeholders) -> key, NONE));
        return PanelTesting.ids(doc);
    }

    private static LocksMenu.View view(boolean target, String owner, boolean manages, boolean password, List<LocksMenu.Buddy> buddies) {
        return new LocksMenu.View(target, owner, manages, password, true, true, true, buddies, "chest (1, 2, 3)", true, false);
    }

    @Test
    void givenNoContainer_whenRendered_thenOnlyBuddiesHaveButtons() {
        List<String> ids = ids(view(false, null, false, false, List.of()));
        assertTrue(ids.contains("add-buddy"));
        for (String id : List.of("protect", "unprotect", "password", "clear-password", "unlock")) assertFalse(ids.contains(id), id);
    }

    @Test
    void givenFreeContainer_whenRendered_thenProtectIsOffered() {
        List<String> ids = ids(view(true, null, false, false, List.of()));
        assertTrue(ids.contains("protect"));
        assertFalse(ids.contains("unprotect"));
        assertFalse(ids.contains("password"));
    }

    @Test
    void givenOwnContainerWithPassword_whenRendered_thenOwnerActionsAreOffered() {
        List<String> ids = ids(view(true, "Me", true, true, List.of()));
        assertTrue(ids.containsAll(List.of("unprotect", "password", "clear-password")));
        assertFalse(ids.contains("unlock"));
        assertFalse(ids.contains("protect"));
    }

    @Test
    void givenOwnContainerWithoutPassword_whenRendered_thenNoClearButton() {
        List<String> ids = ids(view(true, "Me", true, false, List.of()));
        assertTrue(ids.contains("password"));
        assertFalse(ids.contains("clear-password"));
    }

    @Test
    void givenForeignContainerWithPassword_whenRendered_thenOnlyUnlock() {
        List<String> ids = ids(view(true, "Alex", false, true, List.of()));
        assertTrue(ids.contains("unlock"));
        for (String id : List.of("protect", "unprotect", "password", "clear-password")) assertFalse(ids.contains(id), id);
    }

    @Test
    void givenForeignContainerWithoutPassword_whenRendered_thenNoContainerButtons() {
        List<String> ids = ids(view(true, "Alex", false, false, List.of()));
        for (String id : List.of("protect", "unprotect", "password", "clear-password", "unlock")) assertFalse(ids.contains(id), id);
    }

    @Test
    void givenSwitchesOff_whenRendered_thenTheirButtonsAreGone() {
        List<String> ids = ids(new LocksMenu.View(true, "Me", true, true, false, false, false, List.of(new LocksMenu.Buddy(ALEX, "Alex")), "chest", true, false));
        for (String id : List.of("unprotect", "password", "clear-password", "add-buddy", "buddy-" + ALEX)) assertFalse(ids.contains(id), id);
    }

    @Test
    void givenBuddies_whenRendered_thenEachHasARemoveButtonWithConfirm() {
        JsonObject doc = PanelTesting.render(LocksMenu.build(view(false, null, false, false, List.of(new LocksMenu.Buddy(ALEX, "Alex"))),
                key -> key, (key, placeholders) -> key, NONE));
        JsonObject row = PanelTesting.find(doc, "buddy-" + ALEX);
        assertNotNull(row);
        assertEquals("Alex", PanelTesting.plain(row.get("label")));
        assertTrue(row.has("confirm"));
    }

    @Test
    void givenArguments_whenParsed_thenOnlyTheKeyFormIsAccepted() {
        UUID world = UUID.randomUUID();
        assertArrayEquals(new int[]{1, -64, 3}, BlockKeys.parse(LockStore.key(world, 1, -64, 3)).orElseThrow());
        assertTrue(BlockKeys.parse("").isEmpty());
        assertTrue(BlockKeys.parse(null).isEmpty());
        assertTrue(BlockKeys.parse("world:1:2:3").isEmpty());
        assertTrue(BlockKeys.parse(world + ":1:2").isEmpty());
        assertTrue(BlockKeys.parse(world + ":a:2:3").isEmpty());
    }

    /** Every menu text exists in all seven languages, with the same placeholders as English. */
    @Test
    void givenLanguages_whenRead_thenEveryMenuKeyIsThere() throws IOException {
        java.util.Map<String, Object> en = menuKeys("en");
        assertTrue(en.size() > 30);
        for (String language : List.of("de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
            java.util.Map<String, Object> other = menuKeys(language);
            assertEquals(en.keySet(), other.keySet(), language);
            for (String key : en.keySet()) {
                for (String placeholder : List.of("{owner}", "{player}", "{count}", "{command}", "{target}", "{commands}"))
                    assertEquals(en.get(key).toString().contains(placeholder), other.get(key).toString().contains(placeholder), language + " " + key + " " + placeholder);
            }
        }
    }

    @Test void screenRemembersTheTargetAcrossRefreshes() {
        var plugin = mock(LocksPlugin.class);
        var core = mock(Vystorm.vystorm_core.API.class, RETURNS_DEEP_STUBS);
        var menu = new LocksMenu(plugin, core, null);
        var ctx = mock(Vystorm.vystorm_core.panel.PanelContext.class, RETURNS_DEEP_STUBS);
        var player = ctx.player();
        var block = mock(org.bukkit.block.Block.class, RETURNS_DEEP_STUBS);
        when(block.getWorld().getUID()).thenReturn(ALEX);
        when(player.getTargetBlockExact(6)).thenReturn(block);
        when(plugin.protectable(block)).thenReturn(true);
        String arg = menu.sessionTarget(ctx);
        assertEquals(LocksPlugin.key(block), arg);
        verify(ctx.session()).put("locks-target", arg);
        when(ctx.session().get("locks-target")).thenReturn(arg);
        assertEquals(arg, menu.sessionTarget(ctx));
        verify(player).getTargetBlockExact(6);
    }

    @Test void tutorialsTeachTheActualButtonLabelsInEveryLanguage() throws IOException {
        for (String code : List.of("de", "en", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
            var labels = menuKeys(code);
            try (var in = LocksMenuTest.class.getResourceAsStream("/tutorial_" + code + ".yml")) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String key : List.of("add-buddy", "password", "unlock"))
                    assertTrue(text.contains(labels.get(key).toString()), code + " " + key);
            }
        }
    }

    @Test void screenOffersHubReturnAndNamesRemovalTarget() {
        var doc = PanelTesting.render(LocksMenu.build(view(true, "Me", true, true, List.of()), key -> key,
                (key, args) -> key + java.util.Arrays.toString(args), NONE));
        assertTrue(PanelTesting.find(doc, "navigation").toString().contains("hub"));
        assertTrue(PanelTesting.find(doc, "unprotect").get("confirm").toString().contains("chest (1, 2, 3)"));
    }

    @Test void chestNavigationAndConfirmationsUseOnlyVisibleEntries() {
        var menu = mock(LocksMenu.class, RETURNS_DEEP_STUBS);
        var player = mock(org.bukkit.entity.Player.class, RETURNS_DEEP_STUBS);
        var inventory = mock(org.bukkit.inventory.Inventory.class);
        var slots = java.util.stream.IntStream.range(0, 60)
                .mapToObj(i -> new LocksMenu.Buddy(new UUID(0, i), "Buddy" + i)).toList();
        var block = mock(org.bukkit.block.Block.class);
        when(menu.targetArg(player, "key")).thenReturn("key");
        when(menu.block(player, "key")).thenReturn(block);
        when(menu.view(player, block, false)).thenReturn(view(true, "Me", true, true, slots));
        when(menu.core().compat().inventory()).thenReturn(Vystorm.vystorm_core.compat.InventoryCompatInterface.DEFAULT);
        var platform = menu.core().compat().platform();
        when(platform.createInventory(any(), eq(LocksChest.SIZE), nullable(net.kyori.adventure.text.Component.class)))
                .thenAnswer(call -> {
                    when(inventory.getHolder()).thenReturn(call.getArgument(0, LocksChest.class));
                    return inventory;
                });
        when(player.isOnline()).thenReturn(true);
        when(menu.access(player)).thenReturn(true);
        when(player.getOpenInventory().getTopInventory()).thenReturn(inventory);
        var plugin = menu.plugin();
        // the click runs one tick later on the player's thread (Core task group); here at once
        doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                .when(plugin).nextTick(any(), any(Runnable.class));
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class);
             var items = mockConstruction(org.bukkit.inventory.ItemStack.class)) {
            LocksChest.open(menu, player, "key");
            var chest = (LocksChest) inventory.getHolder();
            chest.click(player, LocksChest.SLOT_LOCK);
            verify(plugin.actions()).confirmRemoval(eq(player), eq(block), any());
            verify(plugin.actions(), never()).unprotect(player, block);
            chest.click(player, LocksChest.FIRST_BUDDY);
            chest.click(player, LocksChest.NEXT);
            chest.click(player, LocksChest.FIRST_BUDDY);
            verify(plugin.sharing(), never()).removeBuddy(any(), any(), any());
            chest.click(player, LocksChest.FIRST_BUDDY);
            var expected = slots.get(LocksChest.PAGE_SIZE);
            verify(plugin.sharing()).removeBuddy(player, expected.id(), expected.name());
            chest.click(player, LocksChest.PREVIOUS);
            chest.click(player, LocksChest.BACK);
            verify(player).performCommand("vmenu");
        }
    }

    @Test void ownerSettingsComeBeforeTheDestructiveRemove() {
        var v = new LocksMenu.View(true, "Me", true, true, true, true, true, List.of(), "chest", true, false, true,
                at.esoren.vystormlocks.locks.internal.Access.PRIVATE, false, false);
        List<String> ids = ids(v);
        assertTrue(ids.indexOf("access") < ids.indexOf("unprotect"), ids.toString());
        assertTrue(ids.indexOf("password") < ids.indexOf("unprotect"), ids.toString());
        assertTrue(ids.indexOf("clear-password") < ids.indexOf("unprotect"), ids.toString());
        assertFalse(ids.contains("public"));
    }

    @Test void publicPlacementHasAButtonThatShowsItsState() {
        var idle = new LocksMenu.View(false, null, false, false, true, true, true, List.of(), "", true, false, false,
                at.esoren.vystormlocks.locks.internal.Access.PRIVATE, true, false);
        var running = new LocksMenu.View(false, null, false, false, true, true, true, List.of(), "", true, false, false,
                at.esoren.vystormlocks.locks.internal.Access.PRIVATE, true, true);
        var panel = LocksMenu.build(idle, key -> key, (key, args) -> key, NONE);
        assertEquals("menu.public-start", PanelTesting.plain(PanelTesting.find(PanelTesting.render(panel), "public").get("label")));
        var doc = PanelTesting.render(LocksMenu.build(running, key -> key, (key, args) -> key, NONE));
        assertEquals("menu.public-stop", PanelTesting.plain(PanelTesting.find(doc, "public").get("label")));
    }

    @Test void chestPagesReserveNavigationSlots() {
        var entries = java.util.stream.IntStream.range(0, 90).boxed().toList();
        assertEquals(entries.subList(0, 36), LocksChest.pageEntries(entries, 0));
        assertEquals(entries.subList(36, 72), LocksChest.pageEntries(entries, 1));
        assertEquals(entries.subList(72, 90), LocksChest.pageEntries(entries, 2));
    }

    private static java.util.Map<String, Object> menuKeys(String language) throws IOException {
        try (InputStream in = LocksMenuTest.class.getResourceAsStream("/lang/" + language + ".yml")) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            return yaml.getConfigurationSection("menu").getValues(false);
        }
    }

    /** Load-time trap (LESSONS 2026-11-24): only LocksPicks may name the Core 0.71.0 types. */
    @Test
    void givenOlderCore_whenMenuClassesLoad_thenTheyNameNoNewCoreType() throws IOException {
        for (Class<?> type : List.of(LocksMenu.class, LocksChest.class, LocksMenuEntries.class, LocksPlugin.class)) {
            String pool;
            try (InputStream in = type.getResourceAsStream(type.getSimpleName() + ".class")) {
                pool = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            }
            for (String newer : List.of("vystorm_core/picker/", "FallbackContext")) assertFalse(pool.contains(newer), type.getSimpleName() + " names " + newer);
        }
    }
}
