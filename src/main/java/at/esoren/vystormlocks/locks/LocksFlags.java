package at.esoren.vystormlocks.locks;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.region.AreaFlag;
import Vystorm.vystorm_core.region.AreaFlags;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * The Core-backed implementation is loaded only when Core advertises area flags. Server thread only.
 * Internal, not API.
 */
public interface LocksFlags {
    LocksFlags NONE = new LocksFlags() {};

    default boolean containerLocks(Player player, Block container) { return true; }
    default boolean enforced(Block container) { return true; }
    default boolean autoLock(Player player, Block container) { return true; }
    default boolean worldProtection(Block container) { return true; }

    default boolean worldProtection(Block block, String effect) { return worldProtection(block); }

    static LocksFlags create(boolean supported, Plugin plugin, API core, Lang lang) {
        return supported ? new Registered(plugin, core.area().flags(), lang) : NONE;
    }

    /** Resolves registered area flags on the server thread only. */
    final class Registered implements LocksFlags {
        private final AreaFlag containers, automatic, world;

        private final java.util.Map<String, AreaFlag> effects = new java.util.HashMap<>();

        Registered(Plugin plugin, AreaFlags flags, Lang lang) {
            containers = register(plugin, flags, lang, "container-locks", AreaFlag.Kind.PLAYER);
            automatic = register(plugin, flags, lang, "auto-lock", AreaFlag.Kind.PLAYER);
            for (String effect : java.util.List.of("explosions", "pistons", "fire", "mobs", "hoppers"))
                effects.put(effect, register(plugin, flags, lang, "lock-" + effect, AreaFlag.Kind.WORLD));
            world = register(plugin, flags, lang, "lock-world-protection", AreaFlag.Kind.WORLD);
        }

        private static AreaFlag register(Plugin plugin, AreaFlags flags, Lang lang, String id, AreaFlag.Kind kind) {
            String key = "area-flag." + id;
            return flags.register(plugin, id, kind, lang.ref(key), lang.ref(key + "-desc"));
        }

        @Override public boolean containerLocks(Player player, Block container) {
            return containers.allowedOrTell(player, container.getLocation());
        }

        @Override public boolean enforced(Block container) {
            return containers.allowed(container.getLocation());
        }

        @Override public boolean autoLock(Player player, Block container) {
            return automatic.allowedOrTell(player, container.getLocation());
        }

        @Override public boolean worldProtection(Block container, String effect) {
            try { return effects.get(effect).explicit(container.getLocation()).orElseGet(() -> worldProtection(container)); }
            catch (NoSuchMethodError olderCore) { return worldProtection(container); }
        }

        @Override public boolean worldProtection(Block container) {
            return world.allowed(container.getLocation());
        }
    }
}
