package at.esoren.vystormlocks;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Show the first denial immediately and suppress the same message for two seconds. */
final class DenialMessages {
    private record Denial(String message, UUID owner, long when) {}
    private final Map<UUID, Map<String, Denial>> last = new java.util.concurrent.ConcurrentHashMap<>();

    boolean show(UUID player, String key, String message, UUID owner) {
        long now = System.nanoTime();
        var recent = last.computeIfAbsent(player, ignored -> new HashMap<>());
        recent.values().removeIf(denial -> now - denial.when() >= 2_000_000_000L);
        Denial previous = recent.get(key);
        if (previous != null && java.util.Objects.equals(previous.owner(), owner)
                && previous.message().equals(message)) return false;
        recent.put(key, new Denial(message, owner, now));
        return true;
    }

    void forget(UUID player) { last.remove(player); }
}
