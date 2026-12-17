package at.esoren.vystormlocks.locks.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

/**
 * Bounded staff history. All callers pass operation names and identifiers, never command input. Server thread only.
 * Internal, not API.
 */
public final class LockHistory {
    private final Path file, previous;
    private final Logger log;
    private boolean failed;

    LockHistory(Path store, Logger log) {
        file = store.resolveSibling("locks-history.log");
        previous = file.resolveSibling("locks-history.previous.log");
        this.log = log;
    }

    public void add(String action, String actor, String key) {
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file) && Files.size(file) >= 1_048_576)
                Files.move(file, previous, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(file, Instant.now() + " " + action + " " + actor + " " + key + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            failed = false;
        } catch (IOException failure) {
            if (!failed && log != null) log.warning("Cannot record lock history: " + failure);
            failed = true;
        }
    }

    public List<String> find(String term) throws IOException {
        var recent = new ArrayDeque<String>();
        String search = term == null ? "" : term.toLowerCase(Locale.ROOT);
        for (Path path : List.of(previous, file)) {
            if (!Files.isRegularFile(path)) continue;
            try (var lines = Files.lines(path)) {
                lines.filter(line -> line.toLowerCase(Locale.ROOT).contains(search)).forEach(line -> {
                    if (recent.size() == 50) recent.removeFirst();
                    recent.addLast(line);
                });
            }
        }
        return List.copyOf(recent);
    }
}
