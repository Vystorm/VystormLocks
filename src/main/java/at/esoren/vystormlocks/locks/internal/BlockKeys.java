package at.esoren.vystormlocks.locks.internal;

import java.util.Optional;
import java.util.UUID;

/**
 * Parses block arguments shared by commands and menus on any thread.
 * Internal, not API.
 */
public final class BlockKeys {
    private BlockKeys() {}

    /** x, y, z of a {@code world:x:y:z} argument (the argument comes back from the client: user input). */
    public static Optional<int[]> parse(String arg) {
        if (arg == null || arg.isEmpty() || arg.length() > 120) return Optional.empty();
        String[] parts = arg.split(":");
        if (parts.length != 4) return Optional.empty();
        try {
            UUID.fromString(parts[0]);
            return Optional.of(new int[]{Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3])});
        } catch (IllegalArgumentException bad) {
            return Optional.empty();
        }
    }

    /** Packs coordinates for bulk edit lookups without loading a world. */
    public static long cellKey(int x, int y, int z) { return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL); }
}
