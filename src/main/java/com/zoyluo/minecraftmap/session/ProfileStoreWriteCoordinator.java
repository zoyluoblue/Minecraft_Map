package com.zoyluo.minecraftmap.session;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Orders asynchronous JSON-store writes across profile-writer lifetimes.
 *
 * <p>A reservation is intentionally non-blocking and is made on the client thread when a logical
 * update is accepted. File I/O remains on profile-writer threads. Each normalized store path owns
 * one monotonic revision and one write monitor, so a writer that outlives a profile switch cannot
 * finish after a newer write to the same path. Different store paths remain independent.</p>
 */
final class ProfileStoreWriteCoordinator {
    @FunctionalInterface
    interface SaveAction {
        void save() throws IOException;
    }

    static final class Ticket {
        private final StoreChannel channel;
        private final long revision;

        private Ticket(StoreChannel channel, long revision) {
            this.channel = channel;
            this.revision = revision;
        }
    }

    record ConfigTickets(Ticket transaction, Ticket profile, Ticket global, Ticket server) {
        ConfigTickets {
            Objects.requireNonNull(transaction, "transaction");
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(global, "global");
            Objects.requireNonNull(server, "server");
        }
    }

    private final Object reservationMonitor = new Object();
    private final ConcurrentHashMap<Path, StoreChannel> channels = new ConcurrentHashMap<>();

    Ticket reserve(Path storePath) {
        synchronized (reservationMonitor) {
            return reserveLocked(storePath);
        }
    }

    /** Reserves the profile and global halves of one config update as one logical revision step. */
    ConfigTickets reserveConfig(Path transactionPath, Path profilePath, Path globalPath, Path serverPath) {
        synchronized (reservationMonitor) {
            return new ConfigTickets(
                    reserveLocked(transactionPath),
                    reserveLocked(profilePath),
                    reserveLocked(globalPath),
                    reserveLocked(serverPath)
            );
        }
    }

    /**
     * Saves only if the ticket is still the newest accepted update for its store path.
     *
     * <p>The latest revision is checked while holding the per-path write monitor. If an older save
     * already owns the monitor, a newer reservation can still be accepted immediately; its save
     * will run after the older I/O and therefore be the final write. Exceptions release the monitor
     * normally and never poison later revisions.</p>
     */
    boolean saveIfLatest(Ticket ticket, SaveAction action) throws IOException {
        Objects.requireNonNull(ticket, "ticket");
        Objects.requireNonNull(action, "action");
        return ticket.channel.saveIfLatest(ticket.revision, action);
    }

    int trackedStoreCount() {
        return channels.size();
    }

    private Ticket reserveLocked(Path storePath) {
        Path key = Objects.requireNonNull(storePath, "storePath").toAbsolutePath().normalize();
        return channels.computeIfAbsent(key, ignored -> new StoreChannel()).reserve();
    }

    private static final class StoreChannel {
        private final Object writeMonitor = new Object();
        private final AtomicLong latestRevision = new AtomicLong();

        private Ticket reserve() {
            while (true) {
                long current = latestRevision.get();
                if (current == Long.MAX_VALUE) {
                    throw new IllegalStateException("Profile store write revision is exhausted");
                }
                long next = current + 1L;
                if (latestRevision.compareAndSet(current, next)) {
                    return new Ticket(this, next);
                }
            }
        }

        private boolean saveIfLatest(long revision, SaveAction action) throws IOException {
            synchronized (writeMonitor) {
                if (latestRevision.get() != revision) {
                    return false;
                }
                action.save();
                return true;
            }
        }
    }
}
