package at.esoren.vystormlocks.locks.internal;

import java.util.*;

/**
 * The configured material patterns, compiled once per (re)load: exact names plus one regex per wildcard entry. Any thread.
 * Internal, not API.
 */
public record Patterns(Set<String> exact, List<java.util.regex.Pattern> wildcards, Map<String, Boolean> seen) {
    public static final Patterns NONE = new Patterns(Set.of(), List.of());

    /**
     * The answer per material name is kept (1.9.0): hoppers ask for every item they move, and a wildcard entry
     * would otherwise run its regex each time. Material names are a closed set, so the cache stays small.
     */
    Patterns(Set<String> exact, List<java.util.regex.Pattern> wildcards) {
        this(exact, wildcards, new java.util.concurrent.ConcurrentHashMap<>());
    }

    public static Patterns of(List<String> patterns) {
        Set<String> exact = new HashSet<>(patterns);
        List<java.util.regex.Pattern> wildcards = new ArrayList<>();
        for (String p : patterns) {
            if (p.contains("*")) wildcards.add(java.util.regex.Pattern.compile(
                    String.join(".*", Arrays.stream(p.split("\\*", -1)).map(java.util.regex.Pattern::quote).toList())));
        }
        return new Patterns(exact, List.copyOf(wildcards));
    }

    public boolean matches(String material) {
        if (exact.contains(material)) return true;
        if (wildcards.isEmpty()) return false;
        Boolean known = seen.get(material);
        if (known != null) return known;
        boolean found = false;
        for (java.util.regex.Pattern wildcard : wildcards) if (wildcard.matcher(material).matches()) { found = true; break; }
        seen.put(material, found);
        return found;
    }
}

