package at.esoren.vystormlocks.locks;

import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.storage.LockStore;

import java.util.Set;
import org.bukkit.Location;

/**
 * Deposit-only and view-only containers (1.9.0): which clicks a player without full access may make in a container
 * whose owner chose {@link Access#DEPOSIT} or {@link Access#VIEW}. Plain rules on the click's
 * action name, so they work on every server version (newer actions are simply refused) and are tested without a
 * server. Server thread only.
 */
final class LimitedAccess {
    private LimitedAccess() {}

    /** A container a player looks into with limited access: the block keys of all its parts and what they may do. Server thread only. */
    record View(Set<String> keys, Access access) {
        View { keys = Set.copyOf(keys); }

        /** Whether the open inventory belongs to this container (a double chest reports a point between its halves). */
        boolean shows(Location location) {
            if (location == null || location.getWorld() == null) return false;
            return keys.contains(LockStore.key(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ()));
        }
    }

    /** The stricter of two modes: view-only wins over deposit-only (a double chest whose halves differ). */
    static Access stricter(Access a, Access b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a == Access.PRIVATE || b == Access.PRIVATE) return Access.PRIVATE;
        return a == Access.VIEW || b == Access.VIEW ? Access.VIEW : Access.DEPOSIT;
    }

    /**
     * Whether a click may happen. {@code inTop}: the clicked slot is in the container (not in the player's own
     * inventory); {@code slotEmpty}: that slot holds nothing. Deposit-only allows putting items into the container
     * (placing from the cursor, shift-click from the own inventory, a number key into an empty slot) and every click in
     * the own inventory, but nothing that takes an item out or swaps one. View-only allows only clicks in the own
     * inventory that cannot reach the container. Double-click collecting would gather from the container too and is
     * refused in both.
     */
    static boolean allowsClick(Access access, String action, boolean inTop, boolean slotEmpty) {
        if (access == Access.PRIVATE) return false;
        if ("COLLECT_TO_CURSOR".equals(action)) return false;
        if (!inTop) {
            // a shift-click in the own inventory moves the item into the container
            if ("MOVE_TO_OTHER_INVENTORY".equals(action)) return access == Access.DEPOSIT;
            return true;
        }
        if (access == Access.VIEW) return "NOTHING".equals(action);
        return switch (action) {
            case "NOTHING", "PLACE_ALL", "PLACE_ONE", "PLACE_SOME" -> true;
            // a number key or the off-hand key into an empty slot only puts an item in
            case "HOTBAR_SWAP", "HOTBAR_MOVE_AND_READD", "SWAP_OFFHAND" -> slotEmpty;
            default -> false;
        };
    }
}
