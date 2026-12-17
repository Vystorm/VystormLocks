package at.esoren.vystormlocks.locks.internal;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks password grants on any thread. */
class LockTest {
    @Test void givenPassword_whenChangingMode_thenOnlyPasswordChangesRevokeGrants() {
        var lock = new Lock(UUID.randomUUID(), null, null).withPassword("one");
        assertTrue(lock.withAccess(Access.VIEW).sameGrant(lock));
        assertFalse(lock.withPassword("one").sameGrant(lock));
        assertTrue(lock.matches("one"));
        assertFalse(lock.matches("two"));
    }
}
