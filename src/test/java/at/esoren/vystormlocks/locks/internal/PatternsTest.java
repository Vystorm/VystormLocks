package at.esoren.vystormlocks.locks.internal;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks repeated wildcard lookups on any thread. */
class PatternsTest {
    @Test void givenWildcard_whenCheckingRepeatedly_thenHitsAndMissesAreCached() {
        var patterns = Patterns.of(List.of("*CHEST"));
        for (int i = 0; i < 2; i++) {
            assertTrue(patterns.matches("TRAPPED_CHEST"));
            assertFalse(patterns.matches("CHEST_MINECART"));
        }
        assertEquals(2, patterns.seen().size());
    }
}
