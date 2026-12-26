package at.esoren.vystormlocks.locks.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.Logger;

/**
 * Bounded staff history. All callers pass operation names and identifiers, never command input. {@link #add} only
 * queues the line: one background writer appends the queued lines to the file, so a bulk change never waits for the
 * disk on the server thread. {@link #find} writes what is still queued first and reads the file; call it off the
 * server thread. {@link #close} writes the rest. Any thread. Internal, not API.
 */
public final class LockHistory {
    private static final int QUEUE = 100_000;
    /** Wakes the writer on close; compared by identity, never written. */
    @SuppressWarnings("StringOperationCanBeSimplified")
    private static final String WAKE = new String("");
    private final Path file, previous;
    private final Logger log;
    private final Executor starter;
    private final BlockingQueue<String> queue = new LinkedBlockingQueue<>(QUEUE);
    /** Guards the file: the writer, {@link #find} and {@link #close} append and read under it. */
    private final Object disk = new Object();
    private boolean failed, full, started;
    private volatile boolean closed;

    LockHistory(Path store, Logger log) {
        this(store, log, work -> Thread.ofPlatform().daemon().name("VystormLocks-history").start(work));
    }

    /** {@code starter} starts the writer loop once, on the first line. Package-private for tests. */
    LockHistory(Path store, Logger log, Executor starter) {
        file = store.resolveSibling("locks-history.log");
        previous = file.resolveSibling("locks-history.previous.log");
        this.log = log;
        this.starter = starter;
    }

    public void add(String action, String actor, String key) {
        String line = Instant.now() + " " + action + " " + actor + " " + key + "\n";
        if (closed) { synchronized (disk) { append(List.of(line)); } return; }   // after close nothing would write it later
        if (!queue.offer(line)) {
            synchronized (disk) {
                if (!full && log != null) log.warning("Lock history queue is full; lines are dropped until the disk catches up.");
                full = true;
            }
            return;
        }
        if (closed) writeQueued();   // closed meanwhile: the writer may be gone
        else startWriter();
    }

    private synchronized void startWriter() {
        if (started) return;
        started = true;
        starter.execute(this::run);
    }

    private void run() {
        while (!closed) {
            try {
                String first = queue.take();
                if (first == WAKE) continue;
                List<String> batch = new ArrayList<>();
                batch.add(first);
                queue.drainTo(batch, 4096);
                batch.removeIf(line -> line == WAKE);
                synchronized (disk) { append(batch); }
            } catch (InterruptedException interrupted) {
                if (closed) break;
            }
        }
    }

    /** Appends lines, starting a new file once the current one has 1 MB. Call under {@link #disk}. */
    private void append(List<String> lines) {
        if (lines.isEmpty()) return;
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file) && Files.size(file) >= 1_048_576)
                Files.move(file, previous, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(file, String.join("", lines), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            failed = false;
            full = false;
        } catch (IOException failure) {
            if (!failed && log != null) log.warning("Cannot record lock history: " + failure);
            failed = true;
        }
    }

    /** Writes every queued line now. */
    private void writeQueued() {
        synchronized (disk) {
            List<String> rest = new ArrayList<>();
            queue.drainTo(rest);
            rest.removeIf(line -> line == WAKE);
            append(rest);
        }
    }

    /** The last 50 lines that contain {@code term} (any case). Reads the disk: not on the server thread. */
    public List<String> find(String term) throws IOException {
        writeQueued();
        var recent = new ArrayDeque<String>();
        String search = term == null ? "" : term.toLowerCase(Locale.ROOT);
        synchronized (disk) {
            for (Path path : List.of(previous, file)) {
                if (!Files.isRegularFile(path)) continue;
                try (var lines = Files.lines(path)) {
                    lines.filter(line -> line.toLowerCase(Locale.ROOT).contains(search)).forEach(line -> {
                        if (recent.size() == 50) recent.removeFirst();
                        recent.addLast(line);
                    });
                }
            }
        }
        return List.copyOf(recent);
    }

    /** Stops the writer and writes what is still queued; later lines are written at once. */
    public void close() {
        closed = true;
        writeQueued();
        queue.offer(WAKE);   // the writer wakes up, sees the close and ends
    }
}
