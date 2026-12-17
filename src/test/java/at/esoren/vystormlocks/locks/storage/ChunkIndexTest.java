package at.esoren.vystormlocks.locks.storage;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises chunk boundaries on any thread. */
class ChunkIndexTest {
    @Test void givenNegativeCoordinates_whenRemoved_thenPreviousSnapshotIsUnchanged() {
        var index = new ChunkIndex();
        UUID world = UUID.randomUUID();
        String key = world + ":-1:70:-17";
        index.index(key);
        index.index("bad");
        var copy = index.keysIn(world, -1, -2);
        index.unindex(key);
        assertEquals(List.of(key), copy);
        assertTrue(index.keysIn(world, -1, -2).isEmpty());
    }
}
