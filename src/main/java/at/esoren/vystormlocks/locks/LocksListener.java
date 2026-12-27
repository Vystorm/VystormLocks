package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.menu.LocksChest;

import static at.esoren.vystormlocks.LocksPlugin.Msg;
import static at.esoren.vystormlocks.LocksPlugin.USE;
import static at.esoren.vystormlocks.LocksPlugin.BYPASS;
import static at.esoren.vystormlocks.LocksPlugin.parts;
import static at.esoren.vystormlocks.LocksPlugin.key;

import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import java.io.IOException;
import java.util.*;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Registers the protection stages and handles inventory and player events. Server thread only.
 * Internal, not API.
 */
public final class LocksListener implements Listener {
    private final LocksPlugin plugin;

    public LocksListener(LocksPlugin plugin) { this.plugin = plugin; }

    /**
     * Block break and place go through Core's stages, so Core decides when they run among all Vystorm plugins:
     * the lock denies first (PROTECT), the lock data follows the final outcome (OBSERVE). Neither sees a cancelled event.
     */
    public void handleBlockEvents(EventStages stages) {
        stages.handle(plugin.host(), BlockPlaceEvent.class, EventStage.PROTECT, this::place);
        stages.handle(plugin.host(), BlockPlaceEvent.class, EventStage.OBSERVE, this::placed);
        stages.handle(plugin.host(), BlockBreakEvent.class, EventStage.PROTECT, this::breaking);
        stages.handle(plugin.host(), BlockBreakEvent.class, EventStage.OBSERVE, this::broken);
    }

    /**
     * Every other event in which a lock protects its container also goes through Core's stages: opening (PROTECT, so no
     * feature of another Vystorm plugin acts on a container the player may not open), pistons, entities changing the
     * block, fire, explosions and hoppers. All of them are skipped while the event is cancelled.
     */
    public void handleProtectionEvents(EventStages stages) {
        stages.handle(plugin.host(), org.bukkit.event.player.PlayerJoinEvent.class, EventStage.OBSERVE, this::joined);
        stages.handle(plugin.host(), PlayerInteractEvent.class, EventStage.PROTECT, this::interact);
        stages.handle(plugin.host(), BlockPistonExtendEvent.class, EventStage.PROTECT, this::pistonExtend);
        stages.handle(plugin.host(), BlockPistonRetractEvent.class, EventStage.PROTECT, this::pistonRetract);
        stages.handle(plugin.host(), EntityChangeBlockEvent.class, EventStage.PROTECT, this::entityChange);
        stages.handle(plugin.host(), BlockBurnEvent.class, EventStage.PROTECT, this::burn);
        stages.handle(plugin.host(), EntityExplodeEvent.class, EventStage.PROTECT, this::entityExplode);
        stages.handle(plugin.host(), BlockExplodeEvent.class, EventStage.PROTECT, this::blockExplode);
        stages.handle(plugin.host(), EntityChangeBlockEvent.class, EventStage.OBSERVE, e -> observeDamage(List.of(e.getBlock())));
        stages.handle(plugin.host(), BlockBurnEvent.class, EventStage.OBSERVE, e -> observeDamage(List.of(e.getBlock())));
        stages.handle(plugin.host(), EntityExplodeEvent.class, EventStage.OBSERVE, e -> observeDamage(e.blockList()));
        stages.handle(plugin.host(), BlockExplodeEvent.class, EventStage.OBSERVE, e -> observeDamage(e.blockList()));
        stages.handle(plugin.host(), InventoryMoveItemEvent.class, EventStage.PROTECT, this::hopper);
        stages.handle(plugin.host(), org.bukkit.event.inventory.InventoryClickEvent.class, EventStage.PROTECT, this::limitedClick);
        stages.handle(plugin.host(), org.bukkit.event.inventory.InventoryDragEvent.class, EventStage.PROTECT, this::limitedDrag);
    }

    private boolean foreign(Player player, Lock lock) { return !lock.owner().equals(player.getUniqueId()) && !player.hasPermission(BYPASS); }

    /** Stage PROTECT, registered in {@link #handleBlockEvents}. */
    public void place(BlockPlaceEvent event) {
        if (!plugin.on(Feature.LOCKS)) return; // locks.enabled off: nothing is protected
        Block block = event.getBlockPlaced();
        if (!plugin.protectable(block)) return;
        Player player = event.getPlayer();
        if (plugin.recovering(block)) { event.setCancelled(true); plugin.lang().send(player, "repair-required"); return; }
        // a chest that would join a stranger's protected chest would open it: refuse
        for (Block n : parts(plugin.core().compat().platform(), block)) {
            if (n.getLocation().equals(block.getLocation())) continue;
            Optional<Lock> lock = plugin.store().get(key(n));
            if (lock.isPresent() && foreign(player, lock.get()) && plugin.flags().containerLocks(player, n)) {
                event.setCancelled(true);
                plugin.lang().send(player, "locked", "owner", plugin.name(lock.get().owner()));
                return;
            }
        }
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void placed(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!plugin.protectable(block)) return;
        Player player = event.getPlayer();
        try {
            plugin.store().remove(key(block));   // a lock left on this spot by a block that vanished without being broken
            boolean partnerLocked = false;
            boolean publicSite = false;
            for (Block n : parts(plugin.core().compat().platform(), block)) {
                partnerLocked |= plugin.store().get(key(n)).isPresent();
                publicSite |= plugin.store().reserved(key(n));
            }
            if (publicSite || partnerLocked || !plugin.listed(block.getType()) || !plugin.live(Feature.AUTO_PROTECT) || !player.hasPermission(USE)) return;
            if (!plugin.flags().autoLock(player, block)) return;
            if (plugin.sessions().publicUntil.getOrDefault(player.getUniqueId(), 0L) > System.currentTimeMillis()) {
                return;
            }
            Msg full = plugin.actions().limitReached(player);
            if (full != null) {
                plugin.core().compat().platform().sendActionBar(player, plugin.lang().component(player, full.key(), full.args()));
                return;
            }
            plugin.store().put(key(block), new Lock(player.getUniqueId(), null, null), player.getUniqueId().toString(), "protect");
            int count = plugin.sessions().placements.merge(player.getUniqueId(), 1, Integer::sum);
            if (!plugin.sessions().firstTipShown(player)) {
                String hint = plugin.buddies() ? "auto-protected" : "protected";
                if (plugin.passwords()) hint = plugin.buddies() ? "auto-both" : "auto-password";
                plugin.lang().send(player, hint);
                plugin.sessions().rememberFirstTip(player);
            }
            else plugin.core().compat().platform().sendActionBar(player, plugin.lang().component(player, "placement-count", "count", count));
        } catch (IOException failure) { plugin.fail(player, failure); }
    }

    private void denial(Player player, Map.Entry<String, Lock> entry, String message) {
        UUID owner = entry.getValue().owner();
        if (!plugin.sessions().denials.show(player.getUniqueId(), entry.getKey(), message, owner)) return;
        plugin.lang().send(player, message, "owner", plugin.name(owner));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void interact(PlayerInteractEvent event) {
        if (!plugin.on(Feature.LOCKS) || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Block block = event.getClickedBlock();
        if (!plugin.protectable(block)) return;
        if (plugin.recovering(block) && !event.getPlayer().hasPermission(BYPASS)) {
            Containers.denyOpen(event);
            plugin.lang().send(event.getPlayer(), "repair-required");
            return;
        }
        // every lock of a double chest must allow it
        Access limited = null;
        for (Map.Entry<String, Lock> entry : plugin.locks(block)) {
            if (plugin.mayOpen(event.getPlayer(), entry.getKey(), entry.getValue())) {
                if (event.getPlayer().hasPermission(BYPASS) && plugin.flags().enforced(block) && !plugin.sessions().ordinaryAccess(event.getPlayer().getUniqueId(), entry.getKey(), entry.getValue()))
                    plugin.store().history.add("bypass-open", event.getPlayer().getUniqueId().toString(), entry.getKey());
                continue;
            }
            if (!plugin.flags().containerLocks(event.getPlayer(), block)) return;
            Access access = plugin.accessOf(entry.getValue());
            if (access != Access.PRIVATE && !plugin.door(block)) { limited = LimitedAccess.stricter(limited, access); continue; }
            Containers.denyOpen(event);
            denial(event.getPlayer(), entry, plugin.passwords() && entry.getValue().hasPassword() ? "locked-password" : "locked");
            return;
        }
        Player player = event.getPlayer();
        if (limited == null) { plugin.sessions().limitedViews.remove(player.getUniqueId()); return; }
        Set<String> keys = new HashSet<>();
        for (Block part : parts(plugin.core().compat().platform(), block)) keys.add(key(part));
        plugin.sessions().limitedViews.put(player.getUniqueId(), new LimitedAccess.View(keys, limited));
        if (!player.isSneaking() || event.getItem() == null)
            plugin.core().compat().platform().sendActionBar(player, plugin.lang().component(player, "limited-" + limited.id()));
    }

    /** Stage PROTECT: a click in a deposit-only or view-only container of somebody else (1.9.0). */
    public void limitedClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (plugin.sessions().limitedViews.isEmpty() || !(event.getWhoClicked() instanceof Player player)) return;
        LimitedAccess.View view = plugin.sessions().limitedViews.get(player.getUniqueId());
        org.bukkit.inventory.Inventory top = plugin.core().compat().inventory().top(event.getView());
        if (view == null || !view.shows(top.getLocation())) return;
        boolean inTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        org.bukkit.inventory.ItemStack current = event.getCurrentItem();
        boolean slotEmpty = current == null || current.getType().isAir();
        if (!LimitedAccess.allowsClick(view.access(), event.getAction().name(), inTop, slotEmpty)) refuse(event, player);
    }

    /** A refused click or drag: the client already drew the move, so it gets the real inventory again a tick later. */
    private void refuse(org.bukkit.event.Cancellable event, Player player) {
        event.setCancelled(true);
        plugin.nextTick(player, () -> { if (player.isOnline()) player.updateInventory(); });
    }

    /** Stage PROTECT: dragging items over a deposit-only (allowed) or view-only (refused) container (1.9.0). */
    public void limitedDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (plugin.sessions().limitedViews.isEmpty() || !(event.getWhoClicked() instanceof Player player)) return;
        LimitedAccess.View view = plugin.sessions().limitedViews.get(player.getUniqueId());
        org.bukkit.inventory.Inventory top = plugin.core().compat().inventory().top(event.getView());
        if (view == null || !view.shows(top.getLocation())) return;
        boolean touchesTop = event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize());
        if (touchesTop && view.access() != Access.DEPOSIT) refuse(event, player);
    }

    @EventHandler
    public void limitedClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (!plugin.sessions().limitedViews.isEmpty()) plugin.sessions().limitedViews.remove(event.getPlayer().getUniqueId());
    }

    /** Stage PROTECT, registered in {@link #handleBlockEvents}. */
    public void breaking(BlockBreakEvent event) {
        if (!plugin.on(Feature.LOCKS)) return;
        Block block = event.getBlock();
        if (plugin.on(Feature.DOORS) && doorAbove(event.getPlayer(), block, event)) return;
        if (!plugin.protectable(block)) return;
        if (plugin.recovering(block)) { event.setCancelled(true); plugin.lang().send(event.getPlayer(), "repair-required"); return; }
        for (Map.Entry<String, Lock> entry : plugin.locks(block)) {
            if (!foreign(event.getPlayer(), entry.getValue())) {
                if (!entry.getValue().owner().equals(event.getPlayer().getUniqueId()) && plugin.flags().enforced(block))
                    plugin.store().history.add("bypass-break", event.getPlayer().getUniqueId().toString(), entry.getKey());
                continue;
            }
            if (!plugin.flags().containerLocks(event.getPlayer(), block)) return;
            event.setCancelled(true);
            denial(event.getPlayer(), entry, "locked");
            return;
        }
    }

    /**
     * A door pops off when the block below it goes: a stranger may not break the block a locked door stands on
     * (1.9.0). True when the break was refused.
     */
    private boolean doorAbove(Player player, Block block, BlockBreakEvent event) {
        Block above = block.getRelative(org.bukkit.block.BlockFace.UP);
        if (above == null || above.getType() == null || !above.getType().name().endsWith("_DOOR") || !plugin.protectable(above)) return false;
        for (Map.Entry<String, Lock> entry : plugin.locks(above)) {
            if (!foreign(player, entry.getValue())) continue;
            if (!plugin.flags().containerLocks(player, above)) return false;
            event.setCancelled(true);
            denial(player, entry, "locked");
            return true;
        }
        return false;
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void broken(BlockBreakEvent event) {
        Block block = event.getBlock();
        String k = key(block);
        Optional<Lock> lock = plugin.store().get(k);
        if (lock.isEmpty() && block.getType().name().endsWith("_DOOR")) {
            // the other half of a door carries the lock: the whole door goes, so does its lock
            try {
                for (Block part : parts(plugin.core().compat().platform(), block))
                    if (!part.equals(block) && plugin.store().get(key(part)).isPresent()) plugin.store().remove(key(part), event.getPlayer().getUniqueId().toString());
            } catch (IOException failure) { plugin.fail(event.getPlayer(), failure); }
            return;
        }
        if (lock.isEmpty()) return;
        try {
            plugin.store().remove(k, event.getPlayer().getUniqueId().toString());
            // a protected double chest keeps its protection on the remaining half
            for (Block part : parts(plugin.core().compat().platform(), block)) if (!part.getLocation().equals(block.getLocation()) && plugin.store().get(key(part)).isEmpty())
                plugin.store().put(key(part), lock.get());
        } catch (IOException failure) { plugin.fail(event.getPlayer(), failure); }
    }

    /** Captures the pre-event block on its owning server thread only. */
    private record Damaged(Block block, Material before, Lock lock, List<Block> parts) {}

    void observeDamage(List<Block> affected) {
        List<Damaged> candidates = new ArrayList<>();
        for (Block block : affected) plugin.store().get(key(block)).ifPresent(lock ->
                candidates.add(new Damaged(block, block.getType(), lock, parts(plugin.core().compat().platform(), block))));
        if (!candidates.isEmpty()) plugin.afterWorldChange(candidates.get(0).block().getLocation(), () -> {
            try {
                for (Damaged candidate : candidates) {
                    Block block = candidate.block();
                    if (!loaded(block) || block.getType() == candidate.before()
                            || plugin.store().get(key(block)).orElse(null) != candidate.lock()) continue;
                    for (Block part : candidate.parts()) if (!part.equals(block) && loaded(part)
                            && part.getType() == candidate.before() && plugin.store().get(key(part)).isEmpty())
                        plugin.store().put(key(part), candidate.lock());
                    plugin.store().remove(key(block));
                }
            } catch (IOException failure) { plugin.getLogger().warning("Cannot reconcile damaged containers: " + failure); }
        });
    }

    private static boolean loaded(Block block) {
        return block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4);
    }

    private boolean worldProtected(Block block, String effect) {
        return plugin.protectable(block) && (plugin.recovering(block) || plugin.lockOf(block).isPresent()) && plugin.flags().worldProtection(block, effect);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonExtend(BlockPistonExtendEvent event) {
        if (plugin.on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b, "pistons")) { event.setCancelled(true); return; }
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void pistonRetract(BlockPistonRetractEvent event) {
        if (plugin.on(Feature.PISTONS)) for (Block b : event.getBlocks()) if (worldProtected(b, "pistons")) { event.setCancelled(true); return; }
    }

    /** Withers (and other entities) breaking blocks. Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityChange(EntityChangeBlockEvent event) {
        if (plugin.on(Feature.WITHERS) && worldProtected(event.getBlock(), "mobs")) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void burn(BlockBurnEvent event) {
        if (plugin.on(Feature.FIRE) && worldProtected(event.getBlock(), "fire")) event.setCancelled(true);
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void entityExplode(EntityExplodeEvent event) {
        if (plugin.live(Feature.EXPLOSIONS)) event.blockList().removeIf(b -> worldProtected(b, "explosions"));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void blockExplode(BlockExplodeEvent event) {
        if (plugin.live(Feature.EXPLOSIONS)) event.blockList().removeIf(b -> worldProtected(b, "explosions"));
    }

    /** Stage PROTECT, registered in {@link #handleProtectionEvents}. */
    public void hopper(InventoryMoveItemEvent event) {
        if (!plugin.live(Feature.HOPPERS)) return;
        // 1.9.0: no Inventory.getHolder() here. On Spigot and Paper it copies the whole block state (with its items)
        // for every moved item, the classic hopper lag of lock plugins. An inventory of an entity (hopper or chest
        // minecart) sits in a rail or air block, which is never a protectable block, so the block type tells the same.
        Location to = event.getDestination().getLocation();
        Block destination = to == null ? null : to.getBlock();
        boolean destinationBlock = destination != null && plugin.protectable(destination);
        if (plugin.store().recoveryRequired() && destinationBlock && plugin.recovering(destination)) { event.setCancelled(true); return; }
        Location from = event.getSource().getLocation();
        if (from == null) return;
        Block source = from.getBlock();
        if (!plugin.protectable(source)) return;
        if (plugin.recovering(source)) { event.setCancelled(true); return; }
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(source);
        if (lock.isEmpty()) return;
        UUID destinationOwner = !destinationBlock ? null : plugin.lockOf(destination).map(e -> e.getValue().owner()).orElse(null);
        if (destinationOwner == null && event.getSource().equals(event.getInitiator()) && destination != null
                && destination.equals(Containers.outputOf(source))) return;
        if (!lock.get().getValue().owner().equals(destinationOwner) && plugin.flags().worldProtection(source, "hoppers")) event.setCancelled(true);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        plugin.sessions().quit(player);
        // the ranking keeps showing an owner who leaves under the name they had (memory only, nothing is saved)
        if (plugin.store() != null && plugin.store().owners().containsKey(player.getUniqueId())) plugin.rememberName(player);
    }

    @EventHandler
    public void menuClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (!(plugin.core().compat().inventory().top(event.getView()).getHolder() instanceof LocksChest chest)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != plugin.core().compat().inventory().top(event.getView()) || !(event.getWhoClicked() instanceof Player player)) return;
        chest.click(player, event.getRawSlot());
    }

    @EventHandler
    public void menuDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (plugin.core().compat().inventory().top(event.getView()).getHolder() instanceof LocksChest) event.setCancelled(true);
    }

    public void joined(org.bukkit.event.player.PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player.hasPermission("vystormlocks.admin") && plugin.store().saveProblem() != null) plugin.lang().send(player, "unsaved");
        if (!plugin.buddies()) return;
        try {
            for (UUID owner : plugin.store().notices(player.getUniqueId())) {
                plugin.lang().send(player, "buddy-added-you", "player", plugin.name(owner));
                plugin.store().notified(owner, player.getUniqueId());
            }
        } catch (IOException failure) { plugin.fail(player, failure); }
    }
}
