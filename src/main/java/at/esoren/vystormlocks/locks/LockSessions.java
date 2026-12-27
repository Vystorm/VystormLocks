package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.DenialMessages;
import at.esoren.vystormlocks.locks.internal.Lock;

import static at.esoren.vystormlocks.LocksPlugin.parts;
import static at.esoren.vystormlocks.LocksPlugin.key;

import Vystorm.vystorm_core._uiMethods.settings.PlayerPrefs;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

/**
 * Tracks temporary grants, limited inventories and public placement per player. Server thread only.
 * Internal, not API.
 */
public final class LockSessions {
    private final LocksPlugin plugin;

    public LockSessions(LocksPlugin plugin) { this.plugin = plugin; }

    /** Players who opened a deposit-only or view-only container of somebody else, with what they may do (1.9.0). */
    final Map<UUID, LimitedAccess.View> limitedViews = new java.util.concurrent.ConcurrentHashMap<>();
    /** Suppresses duplicate denial messages per player. */
    final DenialMessages denials = new DenialMessages();
    // Folia: players in different regions are handled by different threads at the same time, so maps written from
    // their events are concurrent.
    final Map<UUID, Integer> placements = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Map<String, Lock>> selections = new java.util.concurrent.ConcurrentHashMap<>();
    /** A password grant and its expiry, readable on any thread. */
    record Remembered(Lock lock, long until) {}
    final Map<UUID, Map<String, Remembered>> remembered = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Long> publicUntil = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Map<String, Lock>> unlocked = new java.util.concurrent.ConcurrentHashMap<>();

    /** Core PlayerPrefs key: the player has seen the first-lock tip, kept across quits and restarts. */
    static final String FIRST_TIP = "first_lock_tip";

    boolean firstTipShown(Player player) { return PlayerPrefs.bool(plugin.host(), player, FIRST_TIP, false); }

    void rememberFirstTip(Player player) { PlayerPrefs.setBool(plugin.host(), player, FIRST_TIP, true); }

    void quit(Player player) {
        denials.forget(player.getUniqueId());
        placements.remove(player.getUniqueId());
        publicUntil.remove(player.getUniqueId());
        selections.remove(player.getUniqueId());
        unlocked.remove(player.getUniqueId());
        limitedViews.remove(player.getUniqueId());
    }

    public void expire() {
        long now = System.currentTimeMillis();
        remembered.entrySet().removeIf(entry -> {
            boolean expired = entry.getValue().values().removeIf(grant -> grant.until() <= now);
            Player player = expired ? Bukkit.getPlayer(entry.getKey()) : null;
            if (player != null) plugin.runFor(player, () -> recheckViewer(player));
            return entry.getValue().isEmpty();
        });
    }

    public boolean ordinaryAccess(UUID id, String key, Lock lock) {
        return lock.owner().equals(id) || (plugin.buddies() && (lock.guests().contains(id) || plugin.store().isBuddy(lock.owner(), id)))
                || (plugin.passwords() && lock.hasPassword() && (lock.sameGrant(unlocked.getOrDefault(id, Map.of()).get(key)) || remembered(id, key, lock)));
    }

    private boolean remembered(UUID id, String key, Lock lock) {
        Remembered grant = remembered.getOrDefault(id, Map.of()).get(key);
        return grant != null && lock.sameGrant(grant.lock()) && grant.until() > System.currentTimeMillis();
    }

    void recheckContainer(Block block) {
        if (block.getState() instanceof org.bukkit.inventory.InventoryHolder holder)
            for (var viewer : List.copyOf(holder.getInventory().getViewers()))
                if (viewer instanceof Player player) recheckViewer(player);
    }

    public void recheckViewer(Player player) {
        var inventory = plugin.core().compat().inventory().top(player.getOpenInventory());
        var holder = inventory.getHolder();
        if (holder instanceof org.bukkit.block.DoubleChest chest) holder = chest.getLeftSide();
        if (!(holder instanceof org.bukkit.block.BlockState state)) return;
        Block block = state.getBlock();
        if (!plugin.on(Feature.LOCKS) || !plugin.enforced(block) || !plugin.protectable(block)) return;
        Access limited = null;
        for (var entry : plugin.locks(block)) if (!plugin.mayOpen(player, entry.getKey(), entry.getValue())) {
            Access access = plugin.accessOf(entry.getValue());
            if (access == Access.PRIVATE || plugin.door(block)) {
                limitedViews.remove(player.getUniqueId());
                player.closeInventory();
                return;
            }
            limited = LimitedAccess.stricter(limited, access);
        }
        // a changed mode applies to who is looking in right now
        if (limited == null) limitedViews.remove(player.getUniqueId());
        else {
            Set<String> keys = new HashSet<>();
            for (Block part : parts(plugin.core().compat().platform(), block)) keys.add(key(part));
            limitedViews.put(player.getUniqueId(), new LimitedAccess.View(keys, limited));
        }
    }

    /** Global timer: hands every player in public placement mode to his own thread (Folia). */
    public void publicIndicators() {
        if (publicUntil.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (UUID id : List.copyOf(publicUntil.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player == null) publicUntil.remove(id);
            else plugin.runFor(player, () -> publicIndicator(player, now));
        }
    }

    private void publicIndicator(Player player, long now) {
        Long until = publicUntil.get(player.getUniqueId());
        if (until == null) return;
        long seconds = (until - now + 999) / 1000;
        if (seconds <= 0 || !plugin.on(Feature.AUTO_PROTECT)) {
            publicUntil.remove(player.getUniqueId(), until);
            if (plugin.on(Feature.AUTO_PROTECT)) plugin.lang().send(player, "public-ended");
        } else plugin.core().compat().platform().sendActionBar(player, plugin.lang().component(player, "public-remaining", "seconds", seconds));
    }

    /** Whether the player's public placement window (from {@link #publicPlacement}) is still running. */
    public boolean publicActive(Player player) {
        Long until = publicUntil.get(player.getUniqueId());
        return until != null && until > System.currentTimeMillis();
    }

    public void publicPlacement(Player player) {
        if (plugin.off(player, Feature.AUTO_PROTECT)) return;
        long now = System.currentTimeMillis();
        Long previous = publicUntil.remove(player.getUniqueId());
        if (previous != null && previous > now) plugin.lang().send(player, "public-ended");
        else {
            publicUntil.put(player.getUniqueId(), now + 300_000);
            plugin.lang().send(player, "public-placement");
        }
    }

    public void resetAccess() {
        unlocked.clear();
        remembered.clear();
        selections.clear();
    }
}
