package at.esoren.vystormlocks;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;

final class LiteMode implements Listener {
    static final String NOTICE = "Running in Lite mode. Install Vystorm Core for menus, settings and more: "
            + "https://www.spigotmc.org/resources/vystorm-core.139848/";
    private static final Set<String> MATERIALS = Set.of("CHEST", "TRAPPED_CHEST", "BARREL", "FURNACE",
            "BLAST_FURNACE", "SMOKER", "HOPPER", "DISPENSER", "DROPPER", "BREWING_STAND", "CRAFTER", "CHISELED_BOOKSHELF");
    private final LockStore store;
    private final DenialMessages denials = new DenialMessages();

    LiteMode(Path file, Logger logger) {
        store = SplitLockStore.open(file, LiteMode::save, logger);
    }

    static void save(Path file, YamlConfiguration yaml) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), "locks-", ".tmp");
        try {
            yaml.save(tmp.toFile());
            if (file.getFileName().toString().endsWith(".last-good")) {
                String problem = YamlCheck.problem(tmp.toFile());
                if (problem != null) throw new IOException("Recovery snapshot validation failed: " + problem);
            }
            try (var channel = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String key(Block b) {
        return LockStore.key(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
    }

    private boolean foreign(Block block, Player player, String action) {
        String key = key(block);
        var lock = store.get(key);
        if (lock.isEmpty() || lock.get().owner().equals(player.getUniqueId())) return false;
        if (!player.hasPermission("vystormlocks.bypass")) return true;
        store.history.add(action, player.getUniqueId().toString(), key);
        return false;
    }

    private static java.util.List<Block> parts(Block block) {
        return Containers.parts(block, Block::getState);
    }

    private static boolean protectable(Block block) {
        String material = block.getType().name();
        return MATERIALS.contains(material) || material.endsWith("COPPER_CHEST") || material.endsWith("SHULKER_BOX");
    }

    private boolean recovering(Block block) {
        return store.recoveryRequired() && protectable(block)
                && parts(block).stream().anyMatch(part -> store.recoveryRequired(key(part)));
    }

    private boolean denied(Block block, Player player, String action) {
        if (recovering(block)) return true;
        return parts(block).stream().anyMatch(part -> foreign(part, player, action));
    }

    @EventHandler public void quit(org.bukkit.event.player.PlayerQuitEvent event) {
        denials.forget(event.getPlayer().getUniqueId());
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        if (event.getPlayer().isOp()) event.getPlayer().sendMessage(NOTICE);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        if (recovering(event.getBlockPlaced())) { event.setCancelled(true); return; }
        for (Block neighbour : parts(event.getBlockPlaced())) {
            if (!neighbour.equals(event.getBlockPlaced()) && foreign(neighbour, event.getPlayer(), "bypass-join")) {
                event.setCancelled(true);
                event.getPlayer().sendMessage("That chest is locked.");
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) throws IOException {
        Block block = event.getBlockPlaced();
        if (protectable(block) && parts(block).stream().noneMatch(part -> store.reserved(key(part))) && event.getPlayer().hasPermission("vystormlocks.use")) {
            for (Block part : parts(block)) {
                if (!part.equals(block) && store.get(key(part)).isPresent()) {
                    // The existing half already owns the pair, including any full-mode password.
                    store.remove(key(block));
                    return;
                }
            }
            store.put(key(block), new LockStore.Lock(event.getPlayer().getUniqueId(), null, null), event.getPlayer().getUniqueId().toString(), "protect");
        } else {
            store.remove(key(block));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block != null && event.getAction() == Action.RIGHT_CLICK_BLOCK && denied(block, event.getPlayer(), "bypass-open")) {
            Containers.denyOpen(event);
            if (denials.show(event.getPlayer().getUniqueId(), key(block), "locked", null)) event.getPlayer().sendMessage("That container is locked.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breaking(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (denied(block, event.getPlayer(), "bypass-break")) {
            event.setCancelled(true);
            if (denials.show(event.getPlayer().getUniqueId(), key(block), "locked", null)) event.getPlayer().sendMessage("That container is locked.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void explosion(org.bukkit.event.entity.EntityExplodeEvent event) {
        if (store.recoveryRequired()) event.blockList().removeIf(this::recovering);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void explosion(org.bukkit.event.block.BlockExplodeEvent event) {
        if (store.recoveryRequired()) event.blockList().removeIf(this::recovering);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void hopper(org.bukkit.event.inventory.InventoryMoveItemEvent event) {
        if (store.recoveryRequired() && (recovering(event.getSource()) || recovering(event.getDestination())))
            event.setCancelled(true);
    }

    private boolean recovering(org.bukkit.inventory.Inventory inventory) {
        var location = inventory.getLocation();
        return location != null && !(inventory.getHolder() instanceof org.bukkit.entity.Entity)
                && recovering(location.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) throws IOException {
        Block block = event.getBlock();
        var lock = store.get(key(block));
        if (lock.isEmpty()) return;
        for (Block part : parts(block)) {
            if (!part.equals(block) && store.get(key(part)).isEmpty()) store.put(key(part), lock.get());
        }
        store.remove(key(block), event.getPlayer().getUniqueId().toString());
    }
}
