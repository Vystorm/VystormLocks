package at.esoren.vystormlocks.locks.internal;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises block arguments on any thread. */
class BlockKeysTest {
    @Test void givenWorldKey_whenParsing_thenRequireWorldAndThreeCoordinates() {
        String world = UUID.randomUUID().toString();
        assertArrayEquals(new int[]{-1, 0, 3}, BlockKeys.parse(world + ":-1:0:3").orElseThrow());
        assertTrue(BlockKeys.parse("unknown:-1:0:3").isEmpty());
        assertTrue(BlockKeys.parse(world + ":-1:0").isEmpty());
    }

    @Test void givenAdjacentCells_whenPacking_thenEachAxisDistinguishesThem() {
        long packed = BlockKeys.cellKey(-1, -64, 15);
        assertNotEquals(packed, BlockKeys.cellKey(0, -64, 15));
        assertNotEquals(packed, BlockKeys.cellKey(-1, -63, 15));
        assertNotEquals(packed, BlockKeys.cellKey(-1, -64, 16));
    }
}
