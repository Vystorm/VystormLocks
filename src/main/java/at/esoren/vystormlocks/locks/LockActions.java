package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.LockLimits;
import at.esoren.vystormlocks.locks.menu.LocksMenu;

import static at.esoren.vystormlocks.LocksPlugin.Msg;
import static at.esoren.vystormlocks.LocksPlugin.USE;
import static at.esoren.vystormlocks.LocksPlugin.BYPASS;
import static at.esoren.vystormlocks.LocksPlugin.key;
import static at.esoren.vystormlocks.LocksPlugin.targetLabel;

import java.io.IOException;
import java.util.*;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

/**
 * Applies manual lock, access and password changes for commands and menus. Server thread only.
 * Internal, not API.
 */
public final class LockActions {
    private final LocksPlugin plugin;

    public LockActions(LocksPlugin plugin) { this.plugin = plugin; }

    public void info(Player player) {
        if (plugin.off(player, Feature.MANUAL)) return;
        Block block = plugin.target(player);
        if (block == null) return;
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(block);
        Block output = Containers.outputOf(block);
        if (output != null) {
            var destination = plugin.lockOf(output);
            boolean allowed = !plugin.live(Feature.HOPPERS) || !plugin.flags().worldProtection(block, "hoppers") || lock.isEmpty()
                    || destination.isEmpty() || lock.get().getValue().owner().equals(destination.get().getValue().owner());
            plugin.lang().send(player, "hopper-output", "from", targetLabel(block), "to", targetLabel(output),
                    "allowed", plugin.lang().plain(player, allowed ? "yes" : "no"));
        }
        if (lock.isEmpty()) { plugin.lang().send(player, "info-free", "command", plugin.hint(player, "vlock", "on", null)); return; }
        Lock l = lock.get().getValue();
        plugin.lang().send(player, "info", "owner", plugin.name(l.owner()), "password", plugin.lang().plain(player, l.hasPassword() ? "yes" : "no"),
                "buddies", plugin.store().buddies(l.owner()).size());
        // 1.9.0: who else may open this one container, and what everybody else may do
        Access access = plugin.accessOf(l);
        if (!l.guests().isEmpty() || access != Access.PRIVATE)
            plugin.lang().send(player, "info-access", "mode", plugin.lang().plain(player, "access." + access.id()),
                    "guests", l.guests().isEmpty() ? "-" : String.join(", ", l.guests().stream().map(plugin::name).sorted(String.CASE_INSENSITIVE_ORDER).toList()));
    }

    // ---- access modes (1.9.0) ------------------------------------------------------------------------------------

    public void access(Player player, String mode) {
        if (plugin.off(player, Feature.ACCESS_MODES)) return;
        Block block = plugin.target(player);
        if (block == null) return;
        Access access = null;
        if (mode != null) for (Access candidate : Access.values())
            if (candidate.id().equalsIgnoreCase(mode) || plugin.lang().plain(player, "access-word." + candidate.id()).equalsIgnoreCase(mode)) access = candidate;
        if (access == null) { plugin.lang().send(player, "access-unknown"); return; }
        plugin.send(player, access(player, block, access));
    }

    /** Sets what everybody without full access may do with this container (both halves of a double chest). */
    public Msg access(Player player, Block block, Access access) {
        Msg off = plugin.offMsg(Feature.ACCESS_MODES);
        if (off != null) return off;
        var lock = plugin.lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        if (plugin.door(block)) return Msg.no("access-containers-only");
        try {
            for (Map.Entry<String, Lock> entry : plugin.locks(block))
                if (entry.getValue().access() != access) plugin.store().put(entry.getKey(), entry.getValue().withAccess(access), player.getUniqueId().toString(), "access-" + access.id());
            plugin.sessions().recheckContainer(block);
            return Msg.ok("access-set", "mode", plugin.lang().plain(player, "access." + access.id()));
        } catch (IOException failure) { return plugin.failed(failure); }
    }

    // ---- lock limits (1.9.0) ---------------------------------------------------------------------------------------

    /** The most locks this player may own, 0 = no limit (switch off, bypass, or no limit configured). */
    int lockLimit(Player player) {
        if (!plugin.on(Feature.LIMITS) || player.hasPermission(BYPASS)) return 0;
        var section = plugin.getConfig().getConfigurationSection("lock-limits");
        Map<String, Integer> ranks = new HashMap<>();
        var rankSection = section == null ? null : section.getConfigurationSection("ranks");
        if (rankSection != null) for (String rank : rankSection.getKeys(false)) ranks.put(rank, rankSection.getInt(rank, 0));
        List<String> nodes = new ArrayList<>();
        for (var info : player.getEffectivePermissions())
            if (info.getValue() && info.getPermission().startsWith(LockLimits.NODE)) nodes.add(info.getPermission());
        return LockLimits.limit(section == null ? 0 : section.getInt("default", 0), ranks, player::hasPermission, nodes);
    }

    /** The refusal when the player already owns as many locks as their limit allows, null otherwise. */
    Msg limitReached(Player player) {
        int max = lockLimit(player);
        if (max <= 0) return null;
        int owned = plugin.store().owners().getOrDefault(player.getUniqueId(), 0);
        return owned >= max ? Msg.no("limit-reached", "count", owned, "max", max) : null;
    }

    public void protect(Player player) {
        if (plugin.off(player, Feature.MANUAL)) return;
        Block block = plugin.target(player);
        if (block != null) plugin.send(player, protect(player, block));
    }

    /** {@code /vlock on} on a given container (the command's looked-at block, or the menu's). */
    public Msg protect(Player player, Block block) {
        Msg off = plugin.offMsg(Feature.MANUAL);
        if (off != null) return off;
        if (plugin.recovering(block)) return Msg.no("repair-required");
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(block);
        if (lock.isPresent()) {
            if (!plugin.enforced(block)) return Msg.no("area-inactive");
            return Msg.no(lock.get().getValue().owner().equals(player.getUniqueId()) ? "already-yours" : "locked", "owner", plugin.name(lock.get().getValue().owner()));
        }
        if (plugin.reserved(block)) return Msg.no("reserved");
        Msg full = limitReached(player);
        if (full != null) return full;
        try {
            plugin.store().put(key(block), new Lock(player.getUniqueId(), null, null), player.getUniqueId().toString(), "protect");
            return Msg.ok(plugin.enforced(block) ? "protected" : "area-inactive");
        } catch (IOException failure) { return plugin.failed(failure); }
    }

    private boolean reachable(Player player, Block block) {
        return player.isOnline() && player.hasPermission(USE) && player.getWorld().equals(block.getWorld())
                && block.getLocation().add(.5, .5, .5).distanceSquared(player.getLocation()) <= LocksMenu.REACH * LocksMenu.REACH
                && plugin.protectable(block);
    }

    /** Why the player may not manage this lock, null when they may (owner or bypass). */
    private Msg notOwned(Player player, Optional<Map.Entry<String, Lock>> lock) {
        if (lock.isEmpty()) return Msg.no("info-free", "command", plugin.hint(player, "vlock", "on", null));
        if (!lock.get().getValue().owner().equals(player.getUniqueId()) && !player.hasPermission(BYPASS))
            return Msg.no("not-yours", "owner", plugin.name(lock.get().getValue().owner()));
        return null;
    }

    public void unprotect(Player player) {
        if (plugin.off(player, Feature.MANUAL)) return;
        Block block = plugin.target(player);
        if (block != null) confirmRemoval(player, block, () -> {});
    }

    public void confirmRemoval(Player player, Block block, Runnable back) {
        var lock = plugin.lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) { plugin.send(player, denied); return; }
        plugin.core().dialogs().confirm(plugin.host(), player, plugin.lang().ref("menu.unprotect-title"),
                plugin.lang().plain(player, "menu.unprotect-text", "target", targetLabel(block)), () -> {
                    if (reachable(player, block) && lock.equals(plugin.lockOf(block))) plugin.send(player, unprotect(player, block));
                    else plugin.lang().send(player, "no-target");
                    back.run();
                }, back, p -> p.isOnline() && p.hasPermission(USE));
    }

    public Msg unprotect(Player player, Block block) {
        Msg off = plugin.offMsg(Feature.MANUAL);
        if (off != null) return off;
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        try { plugin.store().remove(lock.get().getKey(), player.getUniqueId().toString()); return Msg.ok("unprotected"); }
        catch (IOException failure) { return plugin.failed(failure); }
    }

    public void password(Player player, String password) {
        if (plugin.off(player, Feature.PASSWORDS)) return;
        Block block = plugin.target(player);
        if (block == null) return;
        if (password == null || password.isEmpty()) {
            Msg denied = notOwned(player, plugin.lockOf(block));
            if (denied != null) { plugin.send(player, denied); return; }
            if (plugin.menu() == null) plugin.lang().send(player, "menu.prompt-failed", "command", plugin.hint(player, "vlock", "password", "password"));
            else plugin.menu().prompt(player, "menu.password", "menu.password-hint", plugin.hint(player, "vlock", "password", "password"), value -> {
                if (reachable(player, block)) plugin.send(player, password(player, block, value));
                else plugin.lang().send(player, "no-target");
            }, key(block));
        } else plugin.send(player, password(player, block, password.equalsIgnoreCase("clear") ? null : password));
    }

    /** Menu input is literal. Only an explicit removal passes null. */
    public Msg password(Player player, Block block, String password) {
        Msg off = plugin.offMsg(Feature.PASSWORDS);
        if (off != null) return off;
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) return denied;
        boolean clear = password == null;
        if (!clear && (password.length() < 3 || password.length() > 64)) return Msg.no("password-length");
        try {
            plugin.store().put(lock.get().getKey(), lock.get().getValue().withPassword(password), player.getUniqueId().toString(), "password-change");
            plugin.sessions().recheckContainer(block);
            return clear ? Msg.ok("password-cleared") : Msg.ok("password-set", "command", plugin.hint(player, "vlock", "unlock", "password"));
        } catch (IOException failure) { return plugin.failed(failure); }
    }

    public void unlock(Player player, String password) {
        if (plugin.off(player, Feature.PASSWORDS)) return;
        Block block = plugin.target(player);
        if (block != null) plugin.send(player, unlock(player, block, password));
    }

    public Msg unlock(Player player, Block block, String password) {
        Msg off = plugin.offMsg(Feature.PASSWORDS);
        if (off != null) return off;
        Optional<Map.Entry<String, Lock>> lock = plugin.lockOf(block);
        if (lock.isEmpty() || !lock.get().getValue().hasPassword()) return Msg.no("no-password");
        if (password == null || !lock.get().getValue().matches(password)) return Msg.no("wrong-password");
        var current = lock.get().getValue();
        if (current.rememberMinutes() > 0) {
            plugin.sessions().remembered.computeIfAbsent(player.getUniqueId(), ignored -> new java.util.concurrent.ConcurrentHashMap<>()).put(lock.get().getKey(),
                    new LockSessions.Remembered(current, System.currentTimeMillis() + 60_000L * current.rememberMinutes()));
            return Msg.ok("remembered", "minutes", current.rememberMinutes());
        }
        plugin.sessions().unlocked.computeIfAbsent(player.getUniqueId(), k -> new java.util.concurrent.ConcurrentHashMap<>()).put(lock.get().getKey(), lock.get().getValue());
        return Msg.ok("unlocked");
    }

    public void remember(Player player, int minutes) {
        if (plugin.off(player, Feature.PASSWORDS)) return;
        Block block = plugin.target(player);
        if (block == null) return;
        var lock = plugin.lockOf(block);
        Msg denied = notOwned(player, lock);
        if (denied != null) { plugin.send(player, denied); return; }
        var current = lock.get().getValue();
        try {
            plugin.store().put(lock.get().getKey(), new Lock(current.owner(), current.salt(), current.hash(), minutes, current.guests(), UUID.randomUUID(), current.access()),
                    player.getUniqueId().toString(), "remember-duration");
            plugin.sessions().recheckContainer(block);
            plugin.lang().send(player, "remember-setting", "minutes", minutes);
        } catch (IOException failure) { plugin.fail(player, failure); }
    }
}
