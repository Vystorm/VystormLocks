package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.internal.BlockKeys;
import at.esoren.vystormlocks.locks.internal.Lock;
import at.esoren.vystormlocks.locks.storage.LockStore;

import java.io.IOException;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.block.BlockBreakEvent;

/**
 * Reconciles protected cells after a bulk world edit. Server thread only.
 */
final class BulkEdits {
    private final LocksPlugin plugin;

    BulkEdits(LocksPlugin plugin) { this.plugin = plugin; }

    /**
     * Stage OBSERVE of Core's BlocksEditedEvent (see {@link LocksEdits}, Core 0.69.0 or newer): a bulk edit wrote the
     * cells of one chunk without a BlockBreakEvent. A lock whose cell is among them stays only when the cell is still
     * the same kind of protected container; otherwise it is removed, and a double chest moves it to the remaining half
     * like {@link LocksListener#broken}. Only the locks of this chunk are looked at, no chunk is loaded, and an edit that comes back
     * (undo) does not bring a removed lock back.
     */
    void edited(CellEdit edit) {
        List<String> keys = plugin.store().keysIn(edit.world(), edit.chunkX(), edit.chunkZ());
        if (keys.isEmpty()) return;
        Map<Long, String> byCell = new HashMap<>();
        for (String k : keys) {
            String[] p = k.split(":");
            try { byCell.put(BlockKeys.cellKey(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])), k); }
            catch (RuntimeException broken) { /* not a block key */ }
        }
        try {
            for (int i = 0, n = edit.size(); i < n && !byCell.isEmpty(); i++) {
                String k = byCell.get(BlockKeys.cellKey(edit.x(i), edit.y(i), edit.z(i)));
                if (k == null) continue;
                byCell.remove(BlockKeys.cellKey(edit.x(i), edit.y(i), edit.z(i)));
                BlockData before = edit.before(i), after = edit.after(i);
                if (after.getMaterial() == before.getMaterial() && (!plugin.on(Feature.LISTED_ONLY) || plugin.listed(after.getMaterial()))) continue;
                Optional<Lock> lock = plugin.store().get(k);
                if (lock.isEmpty()) continue;
                plugin.store().remove(k);
                moveToPartner(edit, edit.x(i), edit.y(i), edit.z(i), before, lock.get());
            }
        } catch (IOException failure) {
            if (plugin.getLogger() != null) plugin.getLogger().warning("Cannot save locks.yml: " + failure.getMessage());
        }
    }

    /** A removed half of a double chest hands its lock to the other half when that is still a protected container. */
    private void moveToPartner(CellEdit edit, int x, int y, int z, BlockData before, Lock lock) throws IOException {
        if (!(before instanceof org.bukkit.block.data.type.Chest chest) || chest.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE) return;
        org.bukkit.block.BlockFace side = chest.getType() == org.bukkit.block.data.type.Chest.Type.LEFT ? Containers.clockwise(chest.getFacing()) : Containers.clockwise(Containers.clockwise(Containers.clockwise(chest.getFacing())));
        int px = x + side.getModX(), pz = z + side.getModZ();
        Material now = edit.peek(px, y, pz);
        if (now != before.getMaterial() || (plugin.on(Feature.LISTED_ONLY) && !plugin.listed(now))) return;
        String partner = LockStore.key(edit.world(), px, y, pz);
        if (plugin.store().get(partner).isEmpty()) plugin.store().put(partner, lock);
    }
}
