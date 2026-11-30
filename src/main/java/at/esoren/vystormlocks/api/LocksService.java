package at.esoren.vystormlocks.api;

import java.util.Optional;
import java.util.UUID;
import org.bukkit.block.Block;

/**
 * Read-only question to Vystorm Locks: is this block protected, and by whom. Get it from the Bukkit services manager
 * ({@code Bukkit.getServicesManager().load(LocksService.class)}, null while Vystorm Locks is not running). Server
 * thread only. A double chest answers for both halves.
 *
 * @since 1.5.1
 */
public interface LocksService {
    /** True when the block (or the other half of its double chest) has a lock. */
    boolean isLocked(Block block);

    /** The owner of the lock on the block (or on the other half of its double chest), empty when it has none. */
    Optional<UUID> owner(Block block);
}
