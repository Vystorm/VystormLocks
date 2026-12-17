package at.esoren.vystormlocks;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Every feature of the plugin with its on/off key in config.yml. All are on by default, so a config written before a
 * key existed behaves as before. The description shown in {@code /vadmin features} is the language key
 * {@code switches.<id>} ({@link #description()}). The five switches of 1.1.0 keep their names.
 * Server thread only.
 * Internal, not API.
 */
public enum Feature {
    /** Master switch: no container is protected (nothing is denied), the locks stay saved; /vlock and /chestbuddy are off. */
    LOCKS("locks.enabled"),
    /** Older key that keeps its name. */
    AUTO_PROTECT("auto-protect"),
    MANUAL("manual-locks.enabled"),
    LISTED_ONLY("listed-only.enabled"),
    /** Older key that keeps its name. */
    BUDDIES("chest-buddies"),
    /** Older key that keeps its name. */
    PASSWORDS("passwords"),
    /** Older key that keeps its name. */
    HOPPERS("hopper-protection"),
    /** Older key that keeps its name. */
    EXPLOSIONS("explosion-protection"),
    PISTONS("piston-protection.enabled"),
    WITHERS("wither-protection.enabled"),
    FIRE("fire-protection.enabled"),
    /** Doors, trapdoors and fence gates can be locked and are locked when placed (1.9.0). */
    DOORS("doors.enabled"),
    /** Deposit-only and view-only containers for everybody without full access (1.9.0). */
    ACCESS_MODES("access-modes.enabled"),
    /** Most locks per player, by rank permission (1.9.0); the default limit is "no limit". */
    LIMITS("lock-limits.enabled"),
    /** The ranking locks:containers in Core's placeholders (1.4.0; needs Core 0.67.0, otherwise nothing is offered). */
    RANKINGS("rankings.enabled"),
    /** Main-menu tutorial visibility. */
    TUTORIAL("tutorial.enabled");

    final String path;

    Feature(String path) { this.path = path; }

    /** Language key of the one-line description. */
    public String description() { return "switches." + name().toLowerCase(Locale.ROOT).replace('_', '-'); }

    /** Language key of the readable name shown in {@code /vadmin features}. */
    public String label() { return "switch-names." + name().toLowerCase(Locale.ROOT).replace('_', '-'); }

    /** The switches as read from a config; a missing key counts as on. Server thread only.
     * Internal, not API.
     */
    public static final class Switches {
        private final Set<Feature> off = EnumSet.noneOf(Feature.class);

        static Switches read(ConfigurationSection config) {
            Switches switches = new Switches();
            if (config != null) for (Feature feature : values()) if (!config.getBoolean(feature.path, true)) switches.off.add(feature);
            return switches;
        }

        /** Everything on, except the given features. */
        public static Switches without(Feature... off) {
            Switches switches = new Switches();
            switches.off.addAll(List.of(off));
            return switches;
        }

        /** On when its own switch and locks.enabled are on (the tutorial does not depend on locks.enabled). */
        public boolean on(Feature feature) {
            if (off.contains(feature)) return false;
            return feature == LOCKS || feature == TUTORIAL || !off.contains(LOCKS);
        }

        Set<Feature> off() { return off.isEmpty() ? EnumSet.noneOf(Feature.class) : EnumSet.copyOf(off); }

        @Override public boolean equals(Object other) { return other instanceof Switches s && s.off.equals(off); }

        @Override public int hashCode() { return off.hashCode(); }
    }
}
