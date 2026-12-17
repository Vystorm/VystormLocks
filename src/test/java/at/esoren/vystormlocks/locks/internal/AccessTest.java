package at.esoren.vystormlocks.locks.internal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks stored access words on any thread. */
class AccessTest {
    @Test void givenSavedModes_whenRead_thenRoundTripWithPrivateFallback() {
        for (Access mode : Access.values()) assertEquals(mode, Access.of(mode.id()));
        assertEquals(Access.PRIVATE, Access.of(null));
        assertEquals(Access.PRIVATE, Access.of("unknown"));
    }
}
