package at.esoren.vystormlocks.locks.storage;

import at.esoren.vystormlocks.locks.internal.Access;
import at.esoren.vystormlocks.locks.internal.Lock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Appends and replays changes on the server thread only. The writer retires saved entries. */
final class LockJournal {
    private LockJournal() {}

    static void record(LockStore store, String... fields) throws IOException {
        if (store.recoveryRequired) throw new IOException("Lock storage needs repair.");
        Path destination = store.journal();
        Path part = null;
        if (store.split != null) {
            part = switch (fields[0]) {
                case "put-access", "remove" -> store.split.region(fields[1]);
                default -> store.split.players;
            };
            store.split.check(part);
            destination = part.resolveSibling(part.getFileName() + ".journal");
        }
        if (!store.deferred() && store.split == null) return;
        Path directory = Files.createDirectories(destination);
        Path temporary = Files.createTempFile(directory, "entry-", ".tmp");
        try {
            try (var stream = new java.io.FileOutputStream(temporary.toFile());
                 var data = new java.io.DataOutputStream(stream)) {
                for (String field : fields) data.writeUTF(field == null ? "" : field);
                data.flush();
                stream.getChannel().force(true);
            }
            Files.move(temporary, directory.resolve(String.format(Locale.ROOT, "%020d.entry", ++store.sequence)),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            if (part != null) store.split.journaled(part, store.sequence);
        } finally { Files.deleteIfExists(temporary); }
    }

    static void replayJournal(LockStore store) {
        if (!Files.isDirectory(store.journal())) return;
        try (var entries = Files.list(store.journal())) {
            for (Path path : entries.filter(p -> p.getFileName().toString().endsWith(".entry")).sorted().toList()) {
                long number = entryNumber(path);
                if (number <= store.sequence) continue;
                store.sequence = number;
                try (var data = new java.io.DataInputStream(Files.newInputStream(path))) {
                    String operation = data.readUTF(), key = data.readUTF();
                    switch (operation) {
                        case "put", "put-access" -> {
                            UUID owner = UUID.fromString(data.readUTF());
                            String salt = data.readUTF(), hash = data.readUTF();
                            int minutes = 0;
                            Set<UUID> guests = new HashSet<>();
                            Access access = Access.PRIVATE;
                            if (operation.equals("put-access")) {
                                minutes = Integer.parseInt(data.readUTF());
                                String guestIds = data.readUTF();
                                if (!guestIds.isEmpty()) for (String id : guestIds.split(",")) guests.add(UUID.fromString(id));
                                // the access mode came with 1.9.0 as a last field; entries of older versions end before it
                                try { access = Access.of(data.readUTF()); } catch (java.io.EOFException olderEntry) { access = Access.PRIVATE; }
                            }
                            store.locks.put(key, new Lock(owner, salt.isEmpty() ? null : salt, hash.isEmpty() ? null : hash, minutes, guests,
                                    UUID.randomUUID(), access));
                            store.chunks.index(key);
                        }
                        case "remove" -> { store.locks.remove(key); store.chunks.unindex(key); }
                        case "addBuddy" -> {
                            UUID owner = UUID.fromString(key), buddy = UUID.fromString(data.readUTF());
                            store.buddies.computeIfAbsent(owner, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(buddy);
                            store.notices.computeIfAbsent(buddy, k -> new java.util.concurrent.CopyOnWriteArraySet<>()).add(owner);
                        }
                        case "notified" -> store.clearNotice(UUID.fromString(key), UUID.fromString(data.readUTF()));
                        case "removeBuddy" -> {
                            UUID buddy = UUID.fromString(data.readUTF());
                            Set<UUID> set = store.buddies.get(UUID.fromString(key));
                            if (set != null) set.remove(buddy);
                            store.clearNotice(UUID.fromString(key), buddy);
                        }
                        default -> throw new IOException("Unknown journal operation");
                    }
                }
                store.dirty.set(true);
            }
        } catch (IOException | IllegalArgumentException bad) {
            store.recoveryRequired = true;
            if (store.logger != null) store.logger.severe("Cannot replay " + store.journal() + ". A reviewed restore is required: " + bad);
            // Reserve every allocated sequence, including entries after a damaged one. An explicit restore
            // supersedes them all and retains the damaged journal for inspection.
            try (var entries = Files.list(store.journal())) {
                for (Path path : entries.filter(p -> p.getFileName().toString().matches("[0-9]{20}\\.entry")).toList())
                    store.sequence = Math.max(store.sequence, entryNumber(path));
            } catch (IOException | NumberFormatException unavailable) {
                if (store.logger != null) store.logger.warning("Cannot inspect remaining journal entries: " + unavailable);
            }
        }
    }

    private static long entryNumber(Path path) {
        String name = path.getFileName().toString();
        return Long.parseLong(name.substring(0, name.length() - ".entry".length()));
    }

    static void retireJournal(Path journal, long through) throws IOException {
        if (through == 0 || !Files.isDirectory(journal)) return;
        try (var entries = Files.list(journal)) {
            for (Path path : entries.filter(p -> p.getFileName().toString().endsWith(".entry")).toList())
                if (path.getFileName().toString().matches("[0-9]{20}\\.entry") && entryNumber(path) <= through)
                    Files.deleteIfExists(path);
        }
    }
}
