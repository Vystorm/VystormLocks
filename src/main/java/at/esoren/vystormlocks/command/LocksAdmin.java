package at.esoren.vystormlocks.command;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.BlockKeys;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.internal.Patterns;
import at.esoren.vystormlocks.locks.storage.LockStore;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import Vystorm.vystorm_core.lang.Lang;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Staff inspection, recovery and reviewed ownership changes. Server thread only.
 * Internal, not API.
 */
public final class LocksAdmin {
    private final LocksPlugin plugin;
    private final JavaPlugin host;
    private final API core;
    private final Lang lang;
    private final LockStore store;

    public LocksAdmin(LocksPlugin plugin, API core, Lang lang, LockStore store) {
        this.plugin = plugin;
        this.host = plugin.host();
        this.core = core;
        this.lang = lang;
        this.store = store;
    }

    public void register() {
        core.command().register(host, lang, CommandSpec.command("vlockadmin").permission("vystormlocks.admin")
                .executes(ctx -> storageStatus(ctx.sender()))
                .sub("status", s -> s.executes(ctx -> storageStatus(ctx.sender())))
                .sub("review", s -> s.playerOnly().executes(ctx -> review(ctx.player())))
                .sub("assign", s -> s.playerOnly().arg(Arg.word("owner")).executes(ctx -> assign(ctx.player(), ctx.input("owner"))))
                .sub("reserve", s -> s.playerOnly().executes(ctx -> assign(ctx.player(), null)))
                .sub("history", s -> s.arg(Arg.word("term").optional()).executes(ctx -> history(ctx.sender(), ctx.input("term"))))
                .sub("materials", s -> s.arg(Arg.word("patterns").optional())
                        .executes(ctx -> previewMaterials(ctx.sender(), ctx.input("patterns"))))
                .sub("find", s -> s.arg(Arg.word("owner")).arg(Arg.integer("radius", 1, 512).optional())
                        .executes(ctx -> ownership(ctx.sender(), ctx.input("owner"), null, ctx.getOr("radius", 0))))
                .sub("transfer", s -> s.arg(Arg.word("owner")).arg(Arg.word("successor")).arg(Arg.integer("radius", 1, 512).optional())
                        .executes(ctx -> ownership(ctx.sender(), ctx.input("owner"), ctx.input("successor"), ctx.getOr("radius", 0))))
                .sub("validate", s -> s.executes(ctx -> repair(ctx.sender(), false)))
                .sub("restore", s -> s.executes(ctx -> repair(ctx.sender(), true)))
                .build());
    }

    /** Reads the history (up to 2 MB) off the server thread and answers on the sender's thread. */
    void history(CommandSender sender, String term) {
        plugin.async(() -> {
            List<String> rows;
            try { rows = store.history.find(term); }
            catch (IOException failure) {
                plugin.getLogger().warning("Cannot read the lock history: " + failure);
                plugin.reply(sender, () -> lang.send(sender, "admin-history-failed", "error", String.valueOf(failure.getMessage())));
                return;
            }
            plugin.reply(sender, () -> {
                sendCount(sender, rows.size());
                rows.forEach(sender::sendMessage);
            });
        });
    }

    private void sendCount(CommandSender sender, int count) {
        String line = sender instanceof Player ? lang.plain(sender, "admin-count", "count", Integer.toString(count)) : "× " + count;
        sender.sendMessage(line);
    }

    private void ownership(CommandSender sender, String input, String next, int radius) {
        UUID owner = plugin.sharing().account(sender, input), successor = next == null ? null : plugin.sharing().account(sender, next);
        if (owner == null || (next != null && successor == null)) return;
        Location center = sender instanceof Player p ? p.getLocation() : null;
        if (radius > 0 && center == null) { lang.send(sender, "admin-radius-player"); return; }
        Map<String, Lock> selection = new TreeMap<>();
        for (String key : store.keys()) {
            var lock = store.get(key).orElseThrow();
            if (!lock.owner().equals(owner)) continue;
            if (radius > 0 && !within(key, center, radius)) continue;
            selection.put(key, lock);
        }
        sender.sendMessage(owner + " × " + selection.size());
        selection.keySet().stream().limit(50).forEach(sender::sendMessage);
        if (successor == null || successor.equals(owner) || selection.isEmpty()) return;
        Runnable apply = () -> {
            try {
                store.transfer(selection, successor);
                selection.keySet().forEach(key -> store.history.add("transfer", sender.getName(), key + " " + owner + " → " + successor));
                host.getServer().getOnlinePlayers().forEach(plugin.sessions()::recheckViewer);
                sender.sendMessage(owner + " → " + successor + " × " + selection.size());
            } catch (IOException failure) { plugin.fail(sender, failure); }
        };
        if (sender instanceof Player p) core.dialogs().confirm(host, p, lang.ref("transfer-title"),
                plugin.name(owner) + " → " + plugin.name(successor) + " × " + selection.size(), apply, () -> {},
                viewer -> viewer.isOnline() && viewer.hasPermission("vystormlocks.admin"));
        else apply.run();
    }

    private static boolean within(String key, Location center, int radius) {
        var pos = BlockKeys.parse(key);
        if (pos.isEmpty() || !key.startsWith(center.getWorld().getUID() + ":")) return false;
        int[] xyz = pos.get();
        double dx = xyz[0] + .5 - center.getX(), dy = xyz[1] + .5 - center.getY(), dz = xyz[2] + .5 - center.getZ();
        return dx * dx + dy * dy + dz * dz <= radius * radius;
    }

    void review(Player player) {
        var center = player.getLocation();
        int cx = center.getBlockX() >> 4, cz = center.getBlockZ() >> 4;
        int found = 0;
        var world = player.getWorld();
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) {
            if (!world.isChunkLoaded(x, z)) continue;
            for (var state : world.getChunkAt(x, z).getTileEntities()) {
                Block block = state.getBlock();
                if (plugin.protectable(block) && plugin.lockOf(block).isEmpty() && !plugin.reserved(block)) {
                    if (found < 50) player.sendMessage(LocksPlugin.targetLabel(block));
                    found++;
                }
            }
        }
        sendCount(player, found);
    }

    void assign(Player player, String owner) {
        Block block = plugin.target(player);
        if (block == null || plugin.off(player, Feature.LOCKS)) return;
        try {
            if (plugin.lockOf(block).isPresent()) { plugin.actions().info(player); return; }
            if (owner == null) {
                boolean keepPublic = !plugin.reserved(block);
                store.reserve(LocksPlugin.parts(core.compat().platform(), block).stream().map(LocksPlugin::key).toList(), keepPublic);
                store.history.add(keepPublic ? "reserve" : "release", player.getUniqueId().toString(), LocksPlugin.key(block));
                lang.send(player, keepPublic ? "reserved" : "info-free", "command", plugin.hint(player, "vlock", "on", null));
                return;
            }
            if (plugin.reserved(block)) { lang.send(player, "reserved"); return; }
            UUID successor = plugin.sharing().account(player, owner);
            if (successor == null) return;
            store.put(LocksPlugin.key(block), new Lock(successor, null, null), player.getUniqueId().toString(), "assign");
            player.sendMessage(LocksPlugin.targetLabel(block) + " → " + owner);
        } catch (IOException failure) { plugin.fail(player, failure); }
    }

    void storageStatus(CommandSender sender) {
        String state = store.saveProblem();
        if (store.recoveryRequired() && state == null) state = lang.plain(sender, "repair-required") + " locks.repaired.yml → /vlockadmin restore";
        lang.send(sender, "store-status", "count", store.size(), "state", state == null ? lang.plain(sender, "store-ok") : state);
    }

    void previewMaterials(CommandSender sender, String input) {
        List<String> proposed = input == null || input.isBlank() ? plugin.getConfig().getStringList("protect") : List.of(input.split(","));
        for (String pattern : proposed) {
            var matches = LocksPlugin.matchedMaterials(pattern);
            sender.sendMessage(pattern + " → " + (matches.isEmpty() ? "⚠ 0" : String.join(", ", matches)));
        }
        Patterns matcher = Patterns.of(proposed.stream().map(s -> s.toUpperCase(Locale.ROOT)).toList());
        int excluded = 0, unknown = 0;
        for (String key : store.keys()) {
            var pos = BlockKeys.parse(key);
            if (pos.isEmpty()) { unknown++; continue; }
            var world = Bukkit.getWorld(UUID.fromString(key.substring(0, key.indexOf(':'))));
            var xyz = pos.get();
            if (world == null || !world.isChunkLoaded(xyz[0] >> 4, xyz[2] >> 4)) { unknown++; continue; }
            // Folia: blocks of other regions may not be read from this thread; they count as unknown
            if (Vystorm.vystorm_core.schedule.TaskGroup.regionThreaded()
                    && !Vystorm.vystorm_core.schedule.TaskGroup.owns(new Location(world, xyz[0], xyz[1], xyz[2]))) { unknown++; continue; }
            if (!matcher.matches(world.getBlockAt(xyz[0], xyz[1], xyz[2]).getType().name())) excluded++;
        }
        lang.send(sender, "material-preview", "count", excluded, "unknown", unknown);
    }

    private void repair(CommandSender sender, boolean apply) {
        try {
            var candidate = store.readRepair();
            String key = !candidate.repairsPart() ? "repair-preview" : "repair-part-preview";
            Object[] args = !candidate.repairsPart() ? new Object[]{"count", candidate.size()}
                    : new Object[]{"part", candidate.path().toString(), "count", candidate.size()};
            lang.send(sender, key, args);
            if (!apply) return;
            Runnable restore = () -> {
                try {
                    store.restore(candidate);
                    store.history.add("restore", sender.getName(), candidate.path().getFileName().toString());
                    plugin.sessions().resetAccess();
                    host.getServer().getOnlinePlayers().forEach(plugin.sessions()::recheckViewer);
                    storageStatus(sender);
                } catch (IOException failure) { plugin.fail(sender, failure); }
            };
            if (sender instanceof Player player) core.dialogs().confirm(host, player, lang.ref("restore-title"),
                    lang.plain(player, key, args), restore, () -> {},
                    p -> p.isOnline() && p.hasPermission("vystormlocks.admin"));
            else restore.run();
        } catch (IOException failure) { lang.send(sender, "admin-repair-failed", "error", String.valueOf(failure.getMessage())); }
    }
}
