package at.esoren.vystormlocks.command;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks the command tree shape on any thread without running callbacks. */
class LocksCommandsTest {
    @Test void givenPlayerCommands_whenBuilt_thenAllSubcommandsArePresent() {
        assertEquals(Set.of("remember", "select", "grant", "revoke", "access", "public", "info", "on", "off", "password", "unlock"),
                LocksCommands.vlock(null).children().keySet());
        assertEquals(Set.of("add", "remove", "list"), LocksCommands.chestbuddy(null).children().keySet());
    }
}
