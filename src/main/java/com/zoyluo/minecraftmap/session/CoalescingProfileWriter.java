package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.MapConfigStore;
import com.zoyluo.minecraftmap.config.ConfigScopes;
import com.zoyluo.minecraftmap.config.ScopedConfigTransactionStore;
import com.zoyluo.minecraftmap.diagnostics.SessionDiagnostics;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorCode;
import com.zoyluo.minecraftmap.profile.ProfileCatalog;
import com.zoyluo.minecraftmap.profile.ProfileCatalogStore;
import com.zoyluo.minecraftmap.waypoint.WaypointData;
import com.zoyluo.minecraftmap.waypoint.WaypointStore;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One profile writer with exactly three bounded latest-value slots. Repeated catalog, config, or waypoint
 * updates coalesce without retaining an unbounded queue or Minecraft objects.
 */
final class CoalescingProfileWriter implements AutoCloseable {
    private static final long CLOSE_GRACE_MILLIS = 25L;

    interface StoreOperations {
        Path profileConfigPath();

        Path globalConfigPath();

        Path serverConfigPath();

        Path configTransactionPath();

        Path waypointPath();

        Path catalogPath();

        Optional<String> profileConfigRevision();

        Optional<String> globalConfigRevision();

        Optional<String> serverConfigRevision();

        void saveProfileConfig(MapConfig config, String revision) throws IOException;

        void saveGlobalConfig(MapConfig config, String revision) throws IOException;

        void saveServerConfig(MapConfig config, String revision) throws IOException;

        void savePendingConfigTransaction(ScopedConfigTransactionStore.Transaction transaction) throws IOException;

        void commitConfigTransaction(ScopedConfigTransactionStore.Transaction transaction) throws IOException;

        void saveWaypoints(WaypointData waypoints) throws IOException;

        void saveCatalog(ProfileCatalog catalog) throws IOException;
    }

    enum ConfigPersistence {
        COMMITTED,
        JOURNALED_PENDING,
        NOT_RECORDED
    }

    enum WaypointPersistence {
        COMMITTED,
        NOT_RECORDED
    }

    record ConfigSaveReceipt(boolean accepted, CompletableFuture<ConfigPersistence> completion) {
        ConfigSaveReceipt {
            Objects.requireNonNull(completion, "completion");
        }
    }

    record WaypointSaveReceipt(boolean accepted, CompletableFuture<WaypointPersistence> completion) {
        WaypointSaveReceipt {
            Objects.requireNonNull(completion, "completion");
        }
    }

    record CatalogSaveReceipt(boolean accepted, CompletableFuture<Boolean> completion) {
        CatalogSaveReceipt {
            Objects.requireNonNull(completion, "completion");
        }
    }

    private final Object monitor = new Object();
    private final StoreOperations stores;
    private final ProfileStoreWriteCoordinator coordinator;
    private final SessionDiagnostics diagnostics;
    private final Thread worker;
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();

    private ConfigPending pendingConfig;
    private WaypointPending pendingWaypoints;
    private CatalogPending pendingCatalog;
    private int nextKind;
    private boolean accepting = true;
    private boolean finishRequested;
    private boolean saving;
    private boolean savingConfig;
    private boolean savingWaypoints;
    private boolean savingCatalog;

    CoalescingProfileWriter(
            MapConfigStore configStore,
            MapConfigStore globalConfigStore,
            MapConfigStore serverConfigStore,
            ScopedConfigTransactionStore configTransactionStore,
            WaypointStore waypointStore,
            ProfileCatalogStore catalogStore,
            ProfileStoreWriteCoordinator coordinator,
            SessionDiagnostics diagnostics
    ) {
        this(
                new FileStoreOperations(
                        configStore,
                        globalConfigStore,
                        serverConfigStore,
                        configTransactionStore,
                        waypointStore,
                        catalogStore
                ),
                coordinator,
                diagnostics
        );
    }

    CoalescingProfileWriter(
            StoreOperations stores,
            ProfileStoreWriteCoordinator coordinator,
            SessionDiagnostics diagnostics
    ) {
        this.stores = Objects.requireNonNull(stores, "stores");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        worker = new Thread(this::run, "minecraft-map-profile-writer");
        worker.setDaemon(true);
        worker.start();
    }

    boolean saveConfig(MapConfig config) {
        return saveConfigWithReceipt(config).accepted();
    }

    ConfigSaveReceipt saveConfigWithReceipt(MapConfig config) {
        Objects.requireNonNull(config, "config");
        CompletableFuture<ConfigPersistence> completion = new CompletableFuture<>();
        synchronized (monitor) {
            if (!accepting) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
                completion.complete(ConfigPersistence.NOT_RECORDED);
                return new ConfigSaveReceipt(false, completion);
            }
            ProfileStoreWriteCoordinator.ConfigTickets tickets = coordinator.reserveConfig(
                    stores.configTransactionPath(),
                    stores.profileConfigPath(),
                    stores.globalConfigPath(),
                    stores.serverConfigPath()
            );
            ArrayList<CompletableFuture<ConfigPersistence>> completions = new ArrayList<>();
            if (pendingConfig != null) {
                completions.addAll(pendingConfig.completions());
            }
            completions.add(completion);
            ScopedConfigTransactionStore.Transaction transaction =
                    ScopedConfigTransactionStore.Transaction.pending(
                            config,
                            stores.globalConfigRevision(),
                            stores.serverConfigRevision(),
                            stores.profileConfigRevision()
                    );
            pendingConfig = new ConfigPending(
                    ConfigScopes.profileProjection(config),
                    ConfigScopes.globalProjection(config),
                    ConfigScopes.serverProjection(config),
                    transaction,
                    tickets.transaction(),
                    tickets.profile(),
                    tickets.global(),
                    tickets.server(),
                    List.copyOf(completions),
                    new AtomicBoolean()
            );
            monitor.notifyAll();
            return new ConfigSaveReceipt(true, completion);
        }
    }

    boolean saveWaypoints(WaypointData waypoints) {
        return saveWaypointsWithReceipt(waypoints).accepted();
    }

    WaypointSaveReceipt saveWaypointsWithReceipt(WaypointData waypoints) {
        Objects.requireNonNull(waypoints, "waypoints");
        CompletableFuture<WaypointPersistence> completion = new CompletableFuture<>();
        synchronized (monitor) {
            if (!accepting) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
                completion.complete(WaypointPersistence.NOT_RECORDED);
                return new WaypointSaveReceipt(false, completion);
            }
            ArrayList<CompletableFuture<WaypointPersistence>> completions = new ArrayList<>();
            if (pendingWaypoints != null) {
                completions.addAll(pendingWaypoints.completions());
            }
            completions.add(completion);
            pendingWaypoints = new WaypointPending(
                    waypoints,
                    coordinator.reserve(stores.waypointPath()),
                    List.copyOf(completions)
            );
            monitor.notifyAll();
            return new WaypointSaveReceipt(true, completion);
        }
    }

    boolean saveCatalog(ProfileCatalog catalog) {
        return saveCatalogWithReceipt(catalog).accepted();
    }

    CatalogSaveReceipt saveCatalogWithReceipt(ProfileCatalog catalog) {
        Objects.requireNonNull(catalog, "catalog");
        CompletableFuture<Boolean> completion = new CompletableFuture<>();
        synchronized (monitor) {
            if (!accepting) {
                diagnostics.record(SessionErrorCode.PROFILE_WRITER_REJECTED);
                completion.complete(false);
                return new CatalogSaveReceipt(false, completion);
            }
            ArrayList<CompletableFuture<Boolean>> completions = new ArrayList<>();
            if (pendingCatalog != null) {
                completions.addAll(pendingCatalog.completions());
            }
            completions.add(completion);
            pendingCatalog = new CatalogPending(
                    catalog,
                    coordinator.reserve(stores.catalogPath()),
                    List.copyOf(completions)
            );
            monitor.notifyAll();
            return new CatalogSaveReceipt(true, completion);
        }
    }

    int pendingSlots() {
        synchronized (monitor) {
            return (pendingConfig == null ? 0 : 1)
                    + (pendingWaypoints == null ? 0 : 1)
                    + (pendingCatalog == null ? 0 : 1);
        }
    }

    private void run() {
        try {
            while (true) {
                Pending pending;
                synchronized (monitor) {
                    while (pendingConfig == null
                            && pendingWaypoints == null
                            && pendingCatalog == null
                            && !finishRequested) {
                        try {
                            monitor.wait();
                        } catch (InterruptedException ignored) {
                            // Interruption is only a wake-up. Never discard accepted persistent data.
                        }
                    }
                    if (finishRequested
                            && pendingConfig == null
                            && pendingWaypoints == null
                            && pendingCatalog == null) {
                        return;
                    }
                    pending = takeNext();
                    saving = true;
                    savingConfig = pending instanceof ConfigPending;
                    savingWaypoints = pending instanceof WaypointPending;
                    savingCatalog = pending instanceof CatalogPending;
                }
                try {
                    pending.save(stores, coordinator, diagnostics);
                } catch (RuntimeException failure) {
                    // A codec/filesystem implementation bug must not kill the sole worker and make
                    // later accepted slots appear successful while never reaching storage.
                    diagnostics.record(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED);
                    pending.fail();
                } finally {
                    synchronized (monitor) {
                        saving = false;
                        savingConfig = false;
                        savingWaypoints = false;
                        savingCatalog = false;
                        monitor.notifyAll();
                    }
                }
            }
        } finally {
            stopped.complete(null);
        }
    }

    private Pending takeNext() {
        for (int attempt = 0; attempt < 3; attempt++) {
            int kind = Math.floorMod(nextKind + attempt, 3);
            if (kind == 0 && pendingConfig != null) {
                ConfigPending selected = pendingConfig;
                pendingConfig = null;
                nextKind = 1;
                return selected;
            }
            if (kind == 1 && pendingWaypoints != null) {
                WaypointPending selected = pendingWaypoints;
                pendingWaypoints = null;
                nextKind = 2;
                return selected;
            }
            if (kind == 2 && pendingCatalog != null) {
                CatalogPending selected = pendingCatalog;
                pendingCatalog = null;
                nextKind = 0;
                return selected;
            }
        }
        throw new IllegalStateException("No pending profile data is available");
    }

    @Override
    public void close() {
        synchronized (monitor) {
            if (!accepting && finishRequested) {
                return;
            }
            accepting = false;
            finishRequested = true;
            monitor.notifyAll();
        }
        try {
            worker.join(CLOSE_GRACE_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            // Accepted slots continue draining on the daemon worker. Interrupting or clearing them
            // cannot safely cancel an in-progress filesystem operation and can lose profile state.
            diagnostics.record(SessionErrorCode.PROFILE_WRITER_SHUTDOWN_TIMEOUT);
        }
    }

    boolean awaitTermination(long timeoutMillis) throws InterruptedException {
        if (timeoutMillis < 0L) {
            throw new IllegalArgumentException("timeoutMillis cannot be negative");
        }
        worker.join(timeoutMillis);
        return !worker.isAlive();
    }

    CompletableFuture<Void> whenDrained() {
        return stopped;
    }

    boolean configIdle() {
        synchronized (monitor) {
            return pendingConfig == null && !savingConfig;
        }
    }

    boolean catalogIdle() {
        synchronized (monitor) {
            return pendingCatalog == null && !savingCatalog;
        }
    }

    boolean waypointIdle() {
        synchronized (monitor) {
            return pendingWaypoints == null && !savingWaypoints;
        }
    }

    /** Waits for the currently accepted slots without closing the writer or accepting new work here. */
    boolean flushAndAwait(long timeoutMillis) throws InterruptedException {
        if (timeoutMillis < 0L) {
            throw new IllegalArgumentException("timeoutMillis cannot be negative");
        }
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (monitor) {
            while (saving || pendingConfig != null || pendingWaypoints != null || pendingCatalog != null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    return false;
                }
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(monitor, remaining);
            }
            return true;
        }
    }

    private sealed interface Pending permits ConfigPending, WaypointPending, CatalogPending {
        void save(
                StoreOperations stores,
                ProfileStoreWriteCoordinator coordinator,
                SessionDiagnostics diagnostics
        );

        default void fail() {
        }
    }

    private record ConfigPending(
            MapConfig profileConfig,
            MapConfig globalConfig,
            MapConfig serverConfig,
            ScopedConfigTransactionStore.Transaction transaction,
            ProfileStoreWriteCoordinator.Ticket transactionTicket,
            ProfileStoreWriteCoordinator.Ticket profileTicket,
            ProfileStoreWriteCoordinator.Ticket globalTicket,
            ProfileStoreWriteCoordinator.Ticket serverTicket,
            List<CompletableFuture<ConfigPersistence>> completions,
            AtomicBoolean journaled
    ) implements Pending {
        private ConfigPending {
            completions = List.copyOf(completions);
            Objects.requireNonNull(transaction, "transaction");
            Objects.requireNonNull(journaled, "journaled");
        }

        @Override
        public void save(
                StoreOperations stores,
                ProfileStoreWriteCoordinator coordinator,
                SessionDiagnostics diagnostics
        ) {
            boolean ioFailed = false;
            String revision = transaction.transactionId().orElseThrow();
            try {
                if (!coordinator.saveIfLatest(
                        transactionTicket,
                        () -> stores.savePendingConfigTransaction(transaction)
                )) {
                    complete(ConfigPersistence.NOT_RECORDED);
                    return;
                }
                journaled.set(true);
            } catch (IOException failure) {
                diagnostics.record(SessionErrorCode.CONFIG_SAVE_FAILED);
                complete(ConfigPersistence.NOT_RECORDED);
                return;
            }
            try {
                coordinator.saveIfLatest(
                        globalTicket,
                        () -> stores.saveGlobalConfig(globalConfig, revision)
                );
            } catch (IOException failure) {
                ioFailed = true;
            }
            try {
                coordinator.saveIfLatest(
                        serverTicket,
                        () -> stores.saveServerConfig(serverConfig, revision)
                );
            } catch (IOException failure) {
                ioFailed = true;
            }
            if (!ioFailed) {
                try {
                    // The legacy profile file is narrowed only after the new global and server
                    // authorities are durable. A crash can therefore never erase migrated values.
                    coordinator.saveIfLatest(
                            profileTicket,
                            () -> stores.saveProfileConfig(profileConfig, revision)
                    );
                } catch (IOException failure) {
                    ioFailed = true;
                }
            }
            boolean committed = false;
            if (!ioFailed) {
                try {
                    committed = coordinator.saveIfLatest(
                            transactionTicket,
                            () -> stores.commitConfigTransaction(transaction)
                    );
                } catch (IOException failure) {
                    ioFailed = true;
                }
            }
            if (ioFailed) {
                diagnostics.record(SessionErrorCode.CONFIG_SAVE_FAILED);
            }
            complete(!ioFailed && committed
                    ? ConfigPersistence.COMMITTED
                    : ConfigPersistence.JOURNALED_PENDING);
        }

        @Override
        public void fail() {
            complete(journaled.get()
                    ? ConfigPersistence.JOURNALED_PENDING
                    : ConfigPersistence.NOT_RECORDED);
        }

        private void complete(ConfigPersistence status) {
            for (CompletableFuture<ConfigPersistence> completion : completions) {
                completion.complete(status);
            }
        }
    }

    private record WaypointPending(
            WaypointData waypoints,
            ProfileStoreWriteCoordinator.Ticket ticket,
            List<CompletableFuture<WaypointPersistence>> completions
    ) implements Pending {
        private WaypointPending {
            Objects.requireNonNull(waypoints, "waypoints");
            Objects.requireNonNull(ticket, "ticket");
            completions = List.copyOf(completions);
        }

        @Override
        public void save(
                StoreOperations stores,
                ProfileStoreWriteCoordinator coordinator,
                SessionDiagnostics diagnostics
        ) {
            try {
                boolean saved = coordinator.saveIfLatest(ticket, () -> stores.saveWaypoints(waypoints));
                complete(saved ? WaypointPersistence.COMMITTED : WaypointPersistence.NOT_RECORDED);
            } catch (IOException failure) {
                diagnostics.record(SessionErrorCode.WAYPOINT_SAVE_FAILED);
                complete(WaypointPersistence.NOT_RECORDED);
            }
        }

        @Override
        public void fail() {
            complete(WaypointPersistence.NOT_RECORDED);
        }

        private void complete(WaypointPersistence persistence) {
            for (CompletableFuture<WaypointPersistence> completion : completions) {
                completion.complete(persistence);
            }
        }
    }

    private record CatalogPending(
            ProfileCatalog catalog,
            ProfileStoreWriteCoordinator.Ticket ticket,
            List<CompletableFuture<Boolean>> completions
    ) implements Pending {
        private CatalogPending {
            completions = List.copyOf(completions);
        }

        @Override
        public void save(
                StoreOperations stores,
                ProfileStoreWriteCoordinator coordinator,
                SessionDiagnostics diagnostics
        ) {
            try {
                complete(coordinator.saveIfLatest(ticket, () -> stores.saveCatalog(catalog)));
            } catch (IOException failure) {
                diagnostics.record(SessionErrorCode.PROFILE_CATALOG_SAVE_FAILED);
                complete(false);
            }
        }

        @Override
        public void fail() {
            complete(false);
        }

        private void complete(boolean success) {
            for (CompletableFuture<Boolean> completion : completions) {
                completion.complete(success);
            }
        }
    }

    private record FileStoreOperations(
            MapConfigStore profileConfigStore,
            MapConfigStore globalConfigStore,
            MapConfigStore serverConfigStore,
            ScopedConfigTransactionStore configTransactionStore,
            WaypointStore waypointStore,
            ProfileCatalogStore catalogStore
    ) implements StoreOperations {
        private FileStoreOperations {
            Objects.requireNonNull(profileConfigStore, "profileConfigStore");
            Objects.requireNonNull(globalConfigStore, "globalConfigStore");
            Objects.requireNonNull(serverConfigStore, "serverConfigStore");
            Objects.requireNonNull(configTransactionStore, "configTransactionStore");
            Objects.requireNonNull(waypointStore, "waypointStore");
            Objects.requireNonNull(catalogStore, "catalogStore");
        }

        @Override
        public Path profileConfigPath() {
            return profileConfigStore.file();
        }

        @Override
        public Path globalConfigPath() {
            return globalConfigStore.file();
        }

        @Override
        public Path waypointPath() {
            return waypointStore.file();
        }

        @Override
        public Path serverConfigPath() {
            return serverConfigStore.file();
        }

        @Override
        public Path configTransactionPath() {
            return configTransactionStore.file();
        }

        @Override
        public Path catalogPath() {
            return catalogStore.file();
        }

        @Override
        public Optional<String> profileConfigRevision() {
            return profileConfigStore.revisionToken();
        }

        @Override
        public Optional<String> globalConfigRevision() {
            return globalConfigStore.revisionToken();
        }

        @Override
        public Optional<String> serverConfigRevision() {
            return serverConfigStore.revisionToken();
        }

        @Override
        public void saveProfileConfig(MapConfig config, String revision) throws IOException {
            profileConfigStore.saveWithRevision(config, revision);
        }

        @Override
        public void saveGlobalConfig(MapConfig config, String revision) throws IOException {
            globalConfigStore.saveWithRevision(config, revision);
        }

        @Override
        public void saveServerConfig(MapConfig config, String revision) throws IOException {
            serverConfigStore.saveWithRevision(config, revision);
        }

        @Override
        public void savePendingConfigTransaction(
                ScopedConfigTransactionStore.Transaction transaction
        ) throws IOException {
            configTransactionStore.savePending(transaction);
        }

        @Override
        public void commitConfigTransaction(
                ScopedConfigTransactionStore.Transaction transaction
        ) throws IOException {
            configTransactionStore.markCommitted(transaction);
        }

        @Override
        public void saveWaypoints(WaypointData waypoints) throws IOException {
            waypointStore.save(waypoints);
        }

        @Override
        public void saveCatalog(ProfileCatalog catalog) throws IOException {
            catalogStore.save(catalog);
        }
    }
}
