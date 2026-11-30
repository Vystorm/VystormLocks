package at.esoren.vystormlocks;

import at.esoren.vystormlocks.api.LocksService;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.block.Block;

/** The {@link LocksService} registered with the Bukkit services manager. */
final class LocksServiceImpl implements LocksService {
    private final LocksPlugin plugin;

    LocksServiceImpl(LocksPlugin plugin) { this.plugin = plugin; }

    @Override public boolean isLocked(Block block) { return plugin.lockOf(block).isPresent(); }

    @Override public Optional<UUID> owner(Block block) { return plugin.lockOf(block).map(Map.Entry::getValue).map(LockStore.Lock::owner); }
}
