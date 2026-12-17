package at.esoren.vystormlocks.locks.internal;

import java.util.Locale;

/**
 * What everybody without full access (owner, buddy, guest, password) may do with a locked container (1.9.0):
 * nothing ({@link #PRIVATE}, the default), put items in but take none out ({@link #DEPOSIT}, a donation chest), or
 * look inside without changing anything ({@link #VIEW}).
 * Any thread.
 * Internal, not API.
 */
public enum Access {
    PRIVATE, DEPOSIT, VIEW;

    /** The word in locks.yml, the command and the language keys. */
    public String id() { return name().toLowerCase(Locale.ROOT); }

    /** The access of a saved word; anything unknown (an older or broken file) is the safe {@link #PRIVATE}. */
    public static Access of(String id) {
        if (id != null) for (Access access : values()) if (access.id().equalsIgnoreCase(id.trim())) return access;
        return PRIVATE;
    }

    /** The next mode of the menu's cycle button. */
    public Access next() { return values()[(ordinal() + 1) % values().length]; }
}
