package at.esoren.vystormlocks.locks.storage;

import java.util.*;

/** Indexes block keys for bulk edits on any thread, with mutations serialized by the store. */
final class ChunkIndex {
    private final Map<String, Set<String>> chunks = new java.util.concurrent.ConcurrentHashMap<>();

    void clear() { chunks.clear(); }

    /** Chunk key of a block key, or null when the key is not {@code world:x:y:z}. */
    private static String chunkOf(String key) {
        String[] p = key.split(":");
        if (p.length != 4) return null;
        try { return p[0] + ":" + (Integer.parseInt(p[1]) >> 4) + ":" + (Integer.parseInt(p[3]) >> 4); }
        catch (NumberFormatException broken) { return null; }
    }

    void index(String key) {
        String chunk = chunkOf(key);
        if (chunk != null) chunks.computeIfAbsent(chunk, c -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(key);
    }

    void unindex(String key) {
        String chunk = chunkOf(key);
        Set<String> set = chunk == null ? null : chunks.get(chunk);
        if (set != null && set.remove(key) && set.isEmpty()) chunks.remove(chunk);
    }

    /** The keys of the locks inside one chunk, a copy (empty for most chunks); no world access. */
    List<String> keysIn(UUID world, int chunkX, int chunkZ) {
        Set<String> set = chunks.get(world + ":" + chunkX + ":" + chunkZ);
        return set == null ? List.of() : List.copyOf(set);
    }
}
