package at.esoren.vystormlocks.integration;

import at.esoren.vystormlocks.Feature;
import at.esoren.vystormlocks.LocksPlugin;
import at.esoren.vystormlocks.locks.storage.LockStore;

import Vystorm.vystorm_core.CoreApi;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Connects lock statistics to Core placeholders and optional rankings on the server thread only.
 * Internal, not API.
 */
public final class LockStatistics {
    private final LocksPlugin runtime;

    public LockStatistics(LocksPlugin runtime) { this.runtime = runtime; }

    public void rememberName(UUID id, String name) { ownerNames.put(id, name); }

    /** Last known names of lock owners: filled once at the start, then from online players. */
    private final Map<UUID, String> ownerNames = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean rankingsRefused;

    /** The name shown in the ranking: an online player's current name, else the remembered one; never reads a player file. */
    String rankingName(UUID id) {
        Player online = Bukkit.getPlayer(id);
        if (online != null) { ownerNames.put(id, online.getName()); return online.getName(); }
        return ownerNames.getOrDefault(id, id.toString().substring(0, 8));
    }

    /** Offers or removes locks:containers after the switches were read; nothing at all on a Core older than 0.67.0. */
    public void applyRankings() {
        if (runtime.core() == null || runtime.store() == null) return;   // the first loadSettings runs before the store exists
        applyRankings(CoreApi.has("placeholder-rankings"));
    }

    private void applyRankings(boolean coreHasRankings) {
        Throwable refused = rankings(coreHasRankings, runtime.host(), runtime.core()::placeholders, runtime.on(Feature.RANKINGS), runtime::store, this::rankingName,
                key -> runtime.lang() == null ? key : runtime.lang().ref(key));
        if (refused != null && !rankingsRefused) {
            rankingsRefused = true;
            java.util.logging.Logger log = runtime.getLogger();
            if (log != null) log.warning("Rankings not offered: " + refused);
        }
    }

    /**
     * Declares (or removes) the ranking when Core has rankings. The class naming Core's ranking types is only loaded
     * inside this check. Returns the refusal (logged by the caller once), null when it worked or there was nothing to do.
     */
    static Throwable rankings(boolean coreHasRankings, org.bukkit.plugin.Plugin plugin,
                              java.util.function.Supplier<Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderInterface> registry,
                              boolean on, java.util.function.Supplier<LockStore> store, java.util.function.Function<UUID, String> names,
                              java.util.function.UnaryOperator<String> ref) {
        if (!coreHasRankings) return null;
        try {
            LocksRankings.apply(plugin, registry.get(), on, store, names, ref);
            return null;
        } catch (RuntimeException | LinkageError refused) {
            return refused;
        }
    }

    /** The namespace {@code locks}: buddies and protected containers (server thread; empty while switched off). */
    public void registerPlaceholders(Vystorm.vystorm_core._advancedMethods.placeholderHandler.PlaceholderInterface registry) {
        LocksPlaceholders.register(registry, runtime.host(), new LocksPlaceholders.Source() {
            @Override public boolean on(Feature feature) { return runtime.on(feature); }
            @Override public LockStore store() { return runtime.store(); }
        }, key -> runtime.lang() == null ? key : runtime.lang().ref(key));
    }
}
