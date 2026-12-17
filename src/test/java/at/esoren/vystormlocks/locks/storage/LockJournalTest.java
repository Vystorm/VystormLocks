package at.esoren.vystormlocks.locks.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises retirement on any thread in an isolated journal. */
class LockJournalTest {
    @Test void givenMixedEntries_whenRetiringSnapshot_thenLaterAndUnrelatedFilesRemain(@TempDir Path dir) throws Exception {
        Path first = Files.createFile(dir.resolve("00000000000000000001.entry"));
        Path next = Files.createFile(dir.resolve("00000000000000000002.entry"));
        Path other = Files.createFile(dir.resolve("partial.entry"));
        LockJournal.retireJournal(dir, 1);
        assertFalse(Files.exists(first));
        assertTrue(Files.exists(next));
        assertTrue(Files.exists(other));
    }
}
