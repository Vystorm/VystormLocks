package at.esoren.vystormlocks;

import java.util.Set;
import org.bukkit.Location;

/**
 * Deposit-only and view-only containers (1.9.0): which clicks a player without full access may make in a container
 * whose owner chose {@link LockStore.Access#DEPOSIT} or {@link LockStore.Access#VIEW}. Plain rules on the click's
 * action name, so they work on every server version (newer actions are simply refused) and are tested without a
 * server.
 */
final class LimitedAccess {
    private LimitedAccess() {}

    /** A container a player looks into with limited access: the block keys of all its parts and what they may do. */
    record View(Set<String> keys, LockStore.Access access) {
        View { keys = Set.copyOf(keys); }

        /** Whether the open inventory belongs to this container (a double chest reports a point between its halves). */
        boolean shows(Location location) {
            if (location == null || location.getWorld() == null) return false;
            return keys.contains(LockStore.key(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ()));
        }
    }

    /** The stricter of two modes: view-only wins over deposit-only (a double chest whose halves differ). */
    static LockStore.Access stricter(LockStore.Access a, LockStore.Access b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a == LockStore.Access.PRIVATE || b == LockStore.Access.PRIVATE) return LockStore.Access.PRIVATE;
        return a == LockStore.Access.VIEW || b == LockStore.Access.VIEW ? LockStore.Access.VIEW : LockStore.Access.DEPOSIT;
    }

    /**
     * Whether a click may happen. {@code inTop}: the clicked slot is in the container (not in the player's own
     * inventory); {@code slotEmpty}: that slot holds nothing. Deposit-only allows putting items into the container
     * (placing from the cursor, shift-click from the own inventory, a number key into an empty slot) and every click in
     * the own inventory, but nothing that takes an item out or swaps one. View-only allows only clicks in the own
     * inventory that cannot reach the container. Double-click collecting would gather from the container too and is
     * refused in both.
     */
    static boolean allowsClick(LockStore.Access access, String action, boolean inTop, boolean slotEmpty) {
        if (access == LockStore.Access.PRIVATE) return false;
        if ("COLLECT_TO_CURSOR".equals(action)) return false;
        if (!inTop) {
            // a shift-click in the own inventory moves the item into the container
            if ("MOVE_TO_OTHER_INVENTORY".equals(action)) return access == LockStore.Access.DEPOSIT;
            return true;
        }
        if (access == LockStore.Access.VIEW) return "NOTHING".equals(action);
        return switch (action) {
            case "NOTHING", "PLACE_ALL", "PLACE_ONE", "PLACE_SOME" -> true;
            // a number key or the off-hand key into an empty slot only puts an item in
            case "HOTBAR_SWAP", "HOTBAR_MOVE_AND_READD", "SWAP_OFFHAND" -> slotEmpty;
            default -> false;
        };
    }
}
