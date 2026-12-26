package at.esoren.vystormlocks.locks.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** History lines are queued for one background writer; the caller's thread never touches the disk. */
class LockHistoryTest {
    @TempDir Path folder;

    @Test void givenManyLines_whenAdded_thenNothingIsWrittenOnTheCallersThreadAndOneWriterIsStarted() {
        List<Runnable> writers = new ArrayList<>();
        LockHistory history = new LockHistory(folder.resolve("locks.yml"), null, writers::add);
        for (int i = 0; i < 200; i++) history.add("grant", "actor", "key-" + i);
        assertFalse(Files.exists(folder.resolve("locks-history.log")), "add must only queue");
        assertEquals(1, writers.size(), "one writer for all lines");
    }

    @Test void givenQueuedLines_whenFound_thenTheyAreWrittenFirstAndFound() throws Exception {
        LockHistory history = new LockHistory(folder.resolve("locks.yml"), null, work -> { });
        history.add("transfer", "staff", "world:1:2:3 a -> b");
        assertEquals(1, history.find("transfer").size());
        assertTrue(Files.readString(folder.resolve("locks-history.log")).contains("world:1:2:3"));
    }

    @Test void givenARunningWriter_whenClosed_thenEveryLineIsOnDiskAndTheWriterEnds() throws Exception {
        List<Thread> threads = new ArrayList<>();
        LockHistory history = new LockHistory(folder.resolve("locks.yml"), null, work -> threads.add(Thread.ofPlatform().daemon().start(work)));
        for (int i = 0; i < 500; i++) history.add("remove", "actor", "key-" + i);
        history.close();
        threads.get(0).join(5000);
        assertFalse(threads.get(0).isAlive(), "the writer ends after close");
        assertEquals(500, Files.readAllLines(folder.resolve("locks-history.log")).size());
        history.add("restore", "staff", "late");   // after close: written at once
        assertTrue(Files.readString(folder.resolve("locks-history.log")).contains("late"));
    }
}
