package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;

import static at.esoren.vystormlocks.LocksPlugin.Msg;

import java.io.IOException;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * Manages chest buddies and grants on selected containers. Server thread only.
 * Internal, not API.
 */
public final class BuddyActions {
    private final LocksPlugin plugin;

    public BuddyActions(LocksPlugin plugin) { this.plugin = plugin; }

    @SuppressWarnings("deprecation")
    private static OfflinePlayer resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        OfflinePlayer offline = Bukkit.getOfflinePlayer(name);
        return offline.hasPlayedBefore() ? offline : null;
    }

    public UUID account(CommandSender sender, String input) {
        try { return UUID.fromString(input); }
        catch (IllegalArgumentException name) {
            OfflinePlayer player = resolve(input);
            if (player != null) return player.getUniqueId();
            plugin.lang().send(sender, "unknown-player", "player", input);
            return null;
        }
    }

    public void buddyAdd(Player player, String name) {
        if (plugin.off(player, Feature.BUDDIES)) return;
        OfflinePlayer buddy = resolve(name);
        if (buddy == null) { plugin.lang().send(player, "unknown-player", "player", name); return; }
        plugin.send(player, addBuddy(player, buddy.getUniqueId(), buddy.getName()));
    }

    /** Adds a chest buddy by id (command, menu, player picker, player menu); tells an online buddy. */
    public Msg addBuddy(Player player, UUID buddy, String buddyName) {
        Msg off = plugin.offMsg(Feature.BUDDIES);
        if (off != null) return off;
        if (buddy.equals(player.getUniqueId())) return Msg.no("buddy-self");
        int max = Math.max(1, plugin.getConfig().getInt("max-buddies", 32));
        if (!plugin.store().isBuddy(player.getUniqueId(), buddy) && plugin.store().buddies(player.getUniqueId()).size() >= max) return Msg.no("buddy-limit", "max", max);
        try {
            if (!plugin.store().addBuddy(player.getUniqueId(), buddy)) return Msg.no("buddy-already", "player", buddyName);
            Player online = Bukkit.getPlayer(buddy);
            if (online != null) {
                plugin.lang().send(online, "buddy-added-you", "player", player.getName());
                plugin.store().notified(player.getUniqueId(), buddy);
            }
            return Msg.ok("buddy-added", "player", buddyName);
        } catch (IOException failure) { return plugin.failed(failure); }
    }

    public void buddyRemove(Player player, String name) {
        if (plugin.off(player, Feature.BUDDIES)) return;
        OfflinePlayer buddy = resolve(name);
        if (buddy == null) { plugin.lang().send(player, "buddy-missing", "player", name); return; }
        Msg msg = removeBuddy(player, buddy.getUniqueId(), buddy.getName());
        // the command names the player as typed when they were no buddy
        plugin.send(player, msg.ok() || !"buddy-missing".equals(msg.key()) ? msg : Msg.no("buddy-missing", "player", name));
    }

    public Msg removeBuddy(Player player, UUID buddy, String buddyName) {
        Msg off = plugin.offMsg(Feature.BUDDIES);
        if (off != null) return off;
        try {
            if (!plugin.store().removeBuddy(player.getUniqueId(), buddy)) return Msg.no("buddy-missing", "player", buddyName);
            Player online = Bukkit.getPlayer(buddy);
            if (online != null) plugin.sessions().recheckViewer(online);
            return Msg.ok("buddy-removed", "player", buddyName);
        } catch (IOException failure) { return plugin.failed(failure); }
    }

    /** The player's chest buddies (ids). */
    public Set<UUID> buddiesOf(Player player) { return plugin.store().buddies(player.getUniqueId()); }

    public void select(Player player) {
        if (plugin.off(player, Feature.BUDDIES)) return;
        Block block = plugin.target(player);
        if (block == null) return;
        var entries = plugin.locks(block);
        UUID id = player.getUniqueId();
        if (entries.isEmpty() || entries.stream().anyMatch(e -> !e.getValue().owner().equals(id))) {
            plugin.lang().send(player, "no-target");
            return;
        }
        var selected = plugin.sessions().selections.computeIfAbsent(id, ignored -> new LinkedHashMap<>());
        boolean remove = entries.stream().allMatch(e -> selected.get(e.getKey()) == e.getValue());
        for (var entry : entries) {
            if (remove) selected.remove(entry.getKey()); else selected.put(entry.getKey(), entry.getValue());
        }
        plugin.lang().send(player, "selected", "count", selected.size());
    }

    public void share(Player player, String guestName, boolean grant) {
        if (plugin.off(player, Feature.BUDDIES)) return;
        UUID guest = account(player, guestName);
        if (guest == null) return;
        if (guest.equals(player.getUniqueId())) { plugin.lang().send(player, "buddy-self"); return; }
        var selected = plugin.sessions().selections.remove(player.getUniqueId());
        if (selected == null || selected.isEmpty()) { plugin.lang().send(player, "selected", "count", 0); return; }
        try {
            plugin.store().share(selected, guest, grant);
            selected.keySet().forEach(key -> plugin.store().history.add(grant ? "grant" : "revoke", player.getUniqueId().toString(), key + " " + guest));
            Player online = Bukkit.getPlayer(guest);
            if (online != null) plugin.runFor(online, () -> plugin.sessions().recheckViewer(online));
            plugin.lang().send(player, "share-result", "count", selected.size(), "player", guestName, "allowed", plugin.lang().plain(player, grant ? "yes" : "no"));
        } catch (IOException failure) { plugin.fail(player, failure); }
    }

    public void buddyList(Player player) {
        if (plugin.off(player, Feature.BUDDIES)) return;
        Set<UUID> list = plugin.store().buddies(player.getUniqueId());
        if (list.isEmpty()) plugin.lang().send(player, "buddy-none", "command", plugin.hint(player, "chestbuddy", "add", "player"));
        else plugin.lang().send(player, "buddy-list", "players", String.join(", ", list.stream().map(plugin::name).toList()));
        var incoming = plugin.store().sharedBy(player.getUniqueId());
        if (!incoming.isEmpty()) plugin.lang().send(player, "shared-by", "players",
                String.join(", ", incoming.stream().map(plugin::name).sorted(String.CASE_INSENSITIVE_ORDER).toList()));
    }

    public boolean pickable(Player viewer, UUID candidate) {
        return !candidate.equals(viewer.getUniqueId()) && !buddiesOf(viewer).contains(candidate);
    }

    public List<String> addSuggestions(Player viewer, String prefix) {
        return Bukkit.getOnlinePlayers().stream().filter(viewer::canSee)
                .filter(p -> pickable(viewer, p.getUniqueId())).map(Player::getName)
                .filter(n -> n.regionMatches(true, 0, prefix, 0, prefix.length())).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public List<String> buddyNames(Player player) { return plugin.store().buddies(player.getUniqueId()).stream().map(plugin::name).toList(); }
}
