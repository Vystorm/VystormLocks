package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.LocksPlugin;

import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import Vystorm.vystorm_core.blocks.BlocksEditedEvent;
import Vystorm.vystorm_core.blocks.EditedChunk;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

/**
 * Bulk edits (Vystorm Build over 512 cells and other plugins using Core's block writer) change blocks without a
 * BlockBreakEvent; Core announces them with one {@code BlocksEditedEvent} per chunk (Core 0.69.0). This class names
 * that event type, so it is only reached after the version gate in {@link LocksPlugin#onEnable()}. Server thread only.
 * Internal, not API.
 */
public final class LocksEdits {
    /** Core version that has {@code BlocksEditedEvent}. */
    public static final String MIN_CORE = "0.69.0";

    private LocksEdits() {}

    /** Stage OBSERVE: the cells are written already, the event cannot be cancelled. */
    public static void register(LocksPlugin plugin, EventStages stages) {
        BulkEdits edits = new BulkEdits(plugin);
        stages.handle(plugin.host(), BlocksEditedEvent.class, EventStage.OBSERVE, event -> edits.edited(adapt(event.chunk())));
    }

    static CellEdit adapt(EditedChunk chunk) {
        World world = chunk.world();
        return new CellEdit() {
            @Override public UUID world() { return world.getUID(); }
            @Override public int chunkX() { return chunk.chunkX(); }
            @Override public int chunkZ() { return chunk.chunkZ(); }
            @Override public int size() { return chunk.size(); }
            @Override public int x(int i) { return chunk.x(i); }
            @Override public int y(int i) { return chunk.y(i); }
            @Override public int z(int i) { return chunk.z(i); }
            @Override public BlockData before(int i) { return chunk.before(i); }
            @Override public BlockData after(int i) { return chunk.after(i); }
            @Override public Material peek(int x, int y, int z) {
                return world.isChunkLoaded(x >> 4, z >> 4) ? world.getBlockAt(x, y, z).getType() : null;
            }
        };
    }
}
