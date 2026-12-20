package at.esoren.vystormlocks.locks.menu;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Access;

import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core.compat.PlatformCompatInterface;
import Vystorm.vystorm_core.lang.Lang;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The chest form of the locks menu (Spigot, Paper 1.20.6, screens off, or for a moment in water): the container in the
 * top row with its buttons, "Add buddy" top right, the chest buddies below. A buddy is removed with a second click.
 * Every button runs the same code as the command and the screen; the result is the usual chat line. Server thread only.
 * Internal, not API.
 */
public final class LocksChest implements InventoryHolder {
    static final int SIZE = 54;
    static final int SLOT_INFO = 0, SLOT_LOCK = 2, SLOT_PASSWORD = 3, SLOT_CLEAR = 4, SLOT_UNLOCK = 5, SLOT_ACCESS = 6, SLOT_PUBLIC = 7, SLOT_ADD = 8, FIRST_BUDDY = 9;
    static final int PAGE_SIZE = 36, PREVIOUS = 45, BACK = 49, NEXT = 53;
    private int page;

    static <T> List<T> pageEntries(List<T> entries, int page) {
        int start = page * PAGE_SIZE;
        return entries.subList(start, Math.min(start + PAGE_SIZE, entries.size()));
    }

    private final LocksMenu menu;
    private final String arg;
    private final Map<Integer, Consumer<Player>> actions = new HashMap<>();
    private final Map<Integer, LocksMenu.Buddy> buddySlots = new HashMap<>();
    private java.util.UUID armed;
    private Inventory inventory;

    private LocksChest(LocksMenu menu, String arg) {
        this.menu = menu;
        this.arg = arg;
    }

    @Override public Inventory getInventory() { return inventory; }

    /**
     * Opens the chest. {@code arg} is the panel argument; empty (an older Core gives the fallback none, or the menu
     * came from /vmenu) means the container the player looks at now.
     */
    static void open(LocksMenu menu, Player player, String arg) {
        String target = menu.targetArg(player, arg);
        LocksChest chest = new LocksChest(menu, target);
        chest.draw(player);
        player.openInventory(chest.inventory);
    }

    private void draw(Player player) {
        Lang lang = menu.lang();
        PlatformCompatInterface platform = menu.core().compat().platform();
        if (inventory == null) inventory = platform.createInventory(this, SIZE, lang.component(player, "menu.chest-title"));
        inventory.clear();
        actions.clear();
        buddySlots.clear();
        LocksPlugin plugin = menu.plugin();
        Block block = menu.block(player, arg);
        LocksMenu.View v = menu.view(player, block, LocksMenu.BUDDIES.equals(arg));
        // the container
        if (!v.target() && !v.buddiesOnly()) put(SLOT_INFO, item(platform, Material.CHEST, lang.component(player, "menu.container"), lang.lines(player, "menu.no-target")), null);
        else if (v.target() && v.owner() == null) {
            put(SLOT_INFO, item(platform, Material.CHEST, lang.component(player, "menu.container"), lang.lines(player, "menu.free")), null);
            if (v.manual()) put(SLOT_LOCK, item(platform, Material.TRIPWIRE_HOOK, lang.component(player, "menu.protect"), List.of()),
                    p -> withBlock(p, b -> plugin.send(p, plugin.actions().protect(p, b))));
        } else if (v.target()) {
            put(SLOT_INFO, item(platform, Material.CHEST, lang.component(player, "menu.container"),
                    lang.lines(player, !v.passwords() ? "menu.owner-only" : v.password() ? "menu.owner-password" : "menu.owner", "owner", v.owner())), null);
            if (v.manages()) {
                if (v.accessModes()) {
                    Material icon = v.access() == Access.PRIVATE ? Material.IRON_BARS : v.access() == Access.DEPOSIT ? Material.HOPPER : Material.GLASS;
                    Access next = v.access().next();
                    put(SLOT_ACCESS, item(platform, icon, lang.component(player, "menu.access-" + v.access().id()), lang.lines(player, "menu.access-hint")),
                            p -> withBlock(p, b -> plugin.send(p, plugin.actions().access(p, b, next))));
                }
                if (v.manual()) put(SLOT_LOCK, item(platform, Material.BARRIER, lang.component(player, "menu.unprotect"), lang.lines(player, "menu.unprotect-text", "target", v.targetLabel())),
                        p -> withBlock(p, b -> plugin.actions().confirmRemoval(p, b, () -> menu.open(p, arg))));
                if (v.passwords()) {
                    put(SLOT_PASSWORD, item(platform, Material.NAME_TAG, lang.component(player, "menu.password"), lang.lines(player, "menu.password-hint")),
                            p -> menu.prompt(p, "menu.password", "menu.password-hint", plugin.hint(p, "vlock", "password", "password"),
                                    text -> withBlock(p, b -> plugin.send(p, plugin.actions().password(p, b, text))), arg));
                    if (v.password()) put(SLOT_CLEAR, item(platform, Material.SHEARS, lang.component(player, "menu.clear-password"), List.of()),
                            p -> withBlock(p, b -> plugin.send(p, plugin.actions().password(p, b, null))));
                }
            } else if (v.password() && v.passwords()) {
                put(SLOT_UNLOCK, item(platform, Material.TRIPWIRE_HOOK, lang.component(player, "menu.unlock"), lang.lines(player, "menu.unlock-hint")),
                        p -> menu.prompt(p, "menu.unlock", "menu.unlock-hint", plugin.hint(p, "vlock", "unlock", "password"),
                                text -> withBlock(p, b -> plugin.send(p, plugin.actions().unlock(p, b, text))), arg));
            }
        }
        if (v.autoProtect() && !v.buddiesOnly()) put(SLOT_PUBLIC, item(platform, v.publicActive() ? Material.TRIPWIRE_HOOK : Material.OAK_DOOR,
                lang.component(player, v.publicActive() ? "menu.public-stop" : "menu.public-start"),
                lang.lines(player, v.publicActive() ? "menu.public-stop-hint" : "menu.public-start-hint")),
                p -> { plugin.sessions().publicPlacement(p); draw(p); });
        if (v.target() && !v.enforced()) put(1, item(platform, Material.PAPER, lang.component(player, "menu.area-inactive"), List.of()), null);
        put(BACK, item(platform, Material.COMPASS, lang.component(player, "menu.back"), List.of()), p -> p.performCommand("vmenu"));
        // the buddies
        if (v.buddiesOn()) {
            put(SLOT_ADD, item(platform, Material.PLAYER_HEAD, lang.component(player, "menu.add-buddy"), lang.lines(player, "menu.add-buddy-hint")), this::addBuddy);
            int slot = FIRST_BUDDY;
            int lastPage = Math.max(0, v.buddies().size() - 1) / PAGE_SIZE;
            page = Math.min(page, lastPage);
            for (LocksMenu.Buddy buddy : pageEntries(v.buddies(), page)) {
                boolean isArmed = buddy.id().equals(armed);
                put(slot, item(platform, isArmed ? Material.BARRIER : Material.PLAYER_HEAD, Component.text(buddy.name()),
                        lang.lines(player, isArmed ? "menu.chest-buddy-armed" : "menu.chest-buddy", "player", buddy.name())), null);
                buddySlots.put(slot, buddy);
                slot++;
            }
            if (v.buddies().isEmpty()) put(FIRST_BUDDY, item(platform, Material.GRAY_STAINED_GLASS_PANE, lang.component(player, "menu.buddies-none"), List.of()), null);
            if (page > 0) put(PREVIOUS, item(platform, Material.ARROW, lang.component(player, "menu.previous"), List.of()),
                    p -> { page--; draw(p); });
            if (page < lastPage) put(NEXT, item(platform, Material.ARROW, lang.component(player, "menu.next"), List.of()),
                    p -> { page++; draw(p); });
        }
    }

    private void put(int slot, ItemStack item, Consumer<Player> action) {
        inventory.setItem(slot, item);
        if (action != null) actions.put(slot, action);
    }

    private static ItemStack item(PlatformCompatInterface platform, Material material, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(material);
        platform.editMeta(item, meta -> {
            platform.displayName(meta, name.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            platform.lore(meta, lore.stream().map(line -> line.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        });
        return item;
    }

    /** A click in the top inventory (already cancelled by the listener); runs one tick later, never inside the event. */
    public void click(Player player, int slot) {
        LocksMenu.Buddy buddy = buddySlots.get(slot);
        Consumer<Player> action = actions.get(slot);
        menu.plugin().nextTick(player, () -> {
            if (!player.isOnline() || !menu.access(player)) return;
            if (menu.core().compat().inventory().top(player.getOpenInventory()).getHolder() != this || !java.util.Objects.equals(buddy, buddySlots.get(slot))
                    || action != actions.get(slot)) return;
            if (buddy != null) {
                if (buddy.id().equals(armed)) {
                    armed = null;
                    menu.plugin().send(player, menu.plugin().sharing().removeBuddy(player, buddy.id(), buddy.name()));
                } else armed = buddy.id();
                draw(player);
                return;
            }
            if (action == null) return;
            armed = null;
            action.accept(player);
        });
    }

    /** Runs an action on the container of this chest (checked again), then draws the chest again. */
    private void withBlock(Player player, Consumer<Block> action) {
        Block block = menu.block(player, arg);
        if (block == null) menu.lang().send(player, "no-target");
        else action.accept(block);
        // after a text prompt the chest is closed and the prompt opens the menu again itself
        if (player.isOnline() && menu.core().compat().inventory().top(player.getOpenInventory()).getHolder() == this) draw(player);
    }

    private void addBuddy(Player player) {
        if (menu.plugin().off(player, Feature.BUDDIES)) return;
        player.closeInventory();
        if (CoreApi.has("player-picker")) {
            try { LocksPicks.pickBuddy(menu, player, arg); return; }
            catch (LinkageError olderCore) { menu.plugin().getLogger().fine("Player picker not available: " + olderCore); }
        }
        menu.promptBuddy(player, arg);
    }
}
