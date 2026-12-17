package at.esoren.vystormlocks.locks.internal;

import java.util.Collection;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Lock limits per rank (1.9.0): {@code lock-limits.default} for everybody, {@code lock-limits.ranks.<rank>} for players
 * with {@code vystormlocks.limit.<rank>}, and {@code vystormlocks.limit.<number>} as a number of its own. The highest
 * limit a player has applies; 0 means no limit and therefore always wins. Any thread.
 * Internal, not API.
 */
public final class LockLimits {
    public static final String NODE = "vystormlocks.limit.";

    private LockLimits() {}

    /**
     * @param fallback    the default limit (0 = none)
     * @param ranks       rank name to limit
     * @param has         whether the player has a permission
     * @param grantedNodes permission nodes the player has that start with {@link #NODE} (for numbers)
     * @return the limit, 0 = no limit
     */
    public static int limit(int fallback, Map<String, Integer> ranks, Predicate<String> has, Collection<String> grantedNodes) {
        int best = Math.max(0, fallback);
        if (best == 0) return 0;
        for (Map.Entry<String, Integer> rank : ranks.entrySet()) {
            if (!has.test(NODE + rank.getKey())) continue;
            int value = rank.getValue() == null ? 0 : rank.getValue();
            if (value <= 0) return 0;
            best = Math.max(best, value);
        }
        for (String node : grantedNodes) {
            if (!node.startsWith(NODE)) continue;
            try {
                int value = Integer.parseInt(node.substring(NODE.length()));
                if (value <= 0) return 0;
                best = Math.max(best, value);
            } catch (NumberFormatException rankName) { /* a rank name, handled above */ }
        }
        return best;
    }
}
