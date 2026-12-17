package at.esoren.vystormlocks.locks;

import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

/**
 * The cells one bulk edit wrote in one chunk, as Locks needs them. Core-free on purpose: {@link LocksEdits} (the only
 * class that names Core's {@code BlocksEditedEvent}) adapts the event to this, so {@code LocksPlugin} loads on every
 * supported Core. Server thread only.
 */
interface CellEdit {
    UUID world();
    int chunkX();
    int chunkZ();
    int size();
    int x(int i);
    int y(int i);
    int z(int i);
    BlockData before(int i);
    BlockData after(int i);

    /** The block type now at a cell, or null when its chunk is not loaded (never loads a chunk). */
    Material peek(int x, int y, int z);
}
