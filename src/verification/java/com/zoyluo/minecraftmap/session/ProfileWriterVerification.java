package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.ConfigScopes;
import com.zoyluo.minecraftmap.config.ScopedConfigTransactionStore;
import com.zoyluo.minecraftmap.diagnostics.SessionDiagnostics;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorCode;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;
import com.zoyluo.minecraftmap.profile.ProfileCatalog;
import com.zoyluo.minecraftmap.profile.ProfileCatalogEntry;
import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.WaypointData;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Deterministic concurrency scenarios for the package-private profile writer and store gate. */
public final class ProfileWriterVerification {
    private static final long WAIT_SECONDS = 5L;
    private static int checks;

    private ProfileWriterVerification() {
    }

    public static int verify(Path root) throws Exception {
        checks = 0;
        verifyDetachedWriterCannotOverwriteSharedStores(root.resolve("detached"));
        verifySamePathInFlightWriteFinishesBeforeNewRevision(root.resolve("same-path"));
        verifyFailureDoesNotPoisonGate(root.resolve("failure"));
        verifyConfigTransactionOrderAndRuntimeSurvival(root.resolve("config-transaction"));
        verifyCatalogDurabilityReceipt(root.resolve("catalog-receipt"));
        verifyInFlightReceiptCoalescing(root.resolve("in-flight-receipts"));
        verifyWaypointDurabilityReceipts(root.resolve("waypoint-receipts"));
        verifyJournaledConfigBlocksProfileMutation(root.resolve("journal-gate"));
        return checks;
    }

    private static void verifyDetachedWriterCannotOverwriteSharedStores(Path root) throws Exception {
        ProfileStoreWriteCoordinator coordinator = new ProfileStoreWriteCoordinator();
        StoreRecorder recorder = new StoreRecorder();
        Path globalConfig = root.resolve("global/config.json");
        Path catalog = root.resolve("scope/catalog.json");
        ControlledOperations oldStores = new ControlledOperations(
                root.resolve("profile-a/config.json"),
                globalConfig,
                root.resolve("profile-a/waypoints.json"),
                catalog,
                recorder,
                true,
                false
        );
        ControlledOperations newStores = new ControlledOperations(
                root.resolve("profile-b/config.json"),
                globalConfig,
                root.resolve("profile-b/waypoints.json"),
                catalog,
                recorder,
                false,
                false
        );
        SessionDiagnostics oldDiagnostics = new SessionDiagnostics();
        CoalescingProfileWriter oldWriter = new CoalescingProfileWriter(
                oldStores,
                coordinator,
                oldDiagnostics
        );

        MapConfig oldInFlight = MapConfig.defaults().withRadarRangeBlocks(32);
        MapConfig oldLatest = MapConfig.defaults().withRadarRangeBlocks(48);
        MapConfig newest = MapConfig.defaults().withRadarRangeBlocks(112);
        WaypointData oldWaypoints = deathAt(10L);
        WaypointData newWaypoints = deathAt(20L);
        ProfileCatalog oldCatalog = catalog("Old");
        ProfileCatalog newCatalog = catalog("New");

        check(oldWriter.saveConfig(oldInFlight), "old writer accepts its in-flight config");
        oldStores.awaitProfileConfigEntered();
        check(oldWriter.saveConfig(oldLatest), "old writer accepts a newer coalesced profile config");
        check(oldWriter.saveWaypoints(oldWaypoints), "old writer accepts its profile waypoint state");
        check(oldWriter.saveCatalog(oldCatalog), "old writer accepts its shared catalog state");
        check(oldWriter.pendingSlots() == 3, "writer retains exactly three bounded latest-value slots");

        CountDownLatch closeReturned = new CountDownLatch(1);
        Thread closeThread = Thread.ofPlatform().daemon(true).start(() -> {
            oldWriter.close();
            closeReturned.countDown();
        });
        check(closeReturned.await(1L, TimeUnit.SECONDS),
                "blocked file I/O cannot freeze profile close for a long timeout");
        closeThread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        check(!closeThread.isAlive(), "profile close caller returns while the writer drains in background");
        check(oldDiagnostics.snapshot().count(SessionErrorCode.PROFILE_WRITER_SHUTDOWN_TIMEOUT) == 1L,
                "a detached drain records one bounded shutdown-timeout diagnostic");

        CoalescingProfileWriter newWriter = new CoalescingProfileWriter(
                newStores,
                coordinator,
                new SessionDiagnostics()
        );
        check(newWriter.saveConfig(newest), "new writer accepts global and profile config while old I/O blocks");
        check(newWriter.saveWaypoints(newWaypoints), "new writer accepts its own waypoint state");
        check(newWriter.saveCatalog(newCatalog), "new writer accepts the newer shared catalog");
        newWriter.close();
        check(newWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "new writer drains independently of a blocked old profile path");
        check(recorder.last(globalConfig).equals(ConfigScopes.globalProjection(newest)),
                "new global config reaches storage before the detached old writer resumes");
        check(recorder.last(catalog).equals(newCatalog),
                "new catalog reaches storage before the detached old writer resumes");

        oldStores.releaseProfileConfig();
        check(oldWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "detached old writer drains accepted per-profile values after I/O resumes");
        check(recorder.last(oldStores.profileConfigPath()).equals(ConfigScopes.profileProjection(oldLatest)),
                "old profile retains its own latest coalesced config");
        check(recorder.last(oldStores.waypointPath()).equals(oldWaypoints),
                "old profile retains its own waypoint state");
        check(recorder.last(newStores.profileConfigPath()).equals(ConfigScopes.profileProjection(newest)),
                "new profile retains its own config");
        check(recorder.last(newStores.waypointPath()).equals(newWaypoints),
                "new profile retains its own waypoint state");
        check(recorder.last(globalConfig).equals(ConfigScopes.globalProjection(newest)),
                "the newest detached-writer global revision is final");
        check(recorder.last(newStores.serverConfigPath()).equals(ConfigScopes.serverProjection(newest)),
                "the newest detached-writer per-server revision is final");
        check(recorder.values(catalog).equals(List.of(newCatalog)),
                "detached old catalog revisions are skipped after a newer writer reserves the path");
    }

    private static void verifySamePathInFlightWriteFinishesBeforeNewRevision(Path root) throws Exception {
        ProfileStoreWriteCoordinator coordinator = new ProfileStoreWriteCoordinator();
        StoreRecorder recorder = new StoreRecorder();
        Path profileConfig = root.resolve("profile/config.json");
        Path globalConfig = root.resolve("global/config.json");
        Path waypoints = root.resolve("profile/waypoints.json");
        Path catalog = root.resolve("scope/catalog.json");
        ControlledOperations oldStores = new ControlledOperations(
                profileConfig,
                globalConfig,
                waypoints,
                catalog,
                recorder,
                true,
                false
        );
        ControlledOperations newStores = new ControlledOperations(
                profileConfig,
                globalConfig,
                waypoints,
                catalog,
                recorder,
                false,
                false
        );
        CoalescingProfileWriter oldWriter = new CoalescingProfileWriter(
                oldStores,
                coordinator,
                new SessionDiagnostics()
        );
        CoalescingProfileWriter newWriter = new CoalescingProfileWriter(
                newStores,
                coordinator,
                new SessionDiagnostics()
        );
        MapConfig oldConfig = MapConfig.defaults().withRadarRangeBlocks(32);
        MapConfig newConfig = MapConfig.defaults().withRadarRangeBlocks(96);

        check(oldWriter.saveConfig(oldConfig), "old same-path writer accepts its config");
        oldStores.awaitProfileConfigEntered();
        CountDownLatch reservationReturned = new CountDownLatch(1);
        boolean[] accepted = new boolean[1];
        Thread reservationThread = Thread.ofPlatform().daemon(true).start(() -> {
            accepted[0] = newWriter.saveConfig(newConfig);
            reservationReturned.countDown();
        });
        check(reservationReturned.await(1L, TimeUnit.SECONDS),
                "new revision reservation never waits for old file I/O");
        reservationThread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        check(!reservationThread.isAlive() && accepted[0],
                "new same-path writer accepts a newer revision without blocking");
        oldWriter.close();
        newWriter.close();

        oldStores.releaseProfileConfig();
        check(oldWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "old same-path writer terminates after release");
        check(newWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "new same-path writer terminates after the old write");
        check(recorder.values(profileConfig).equals(List.of(
                        ConfigScopes.profileProjection(oldConfig),
                        ConfigScopes.profileProjection(newConfig)
                )),
                "same-path serialization makes the newer revision the final profile config");
        check(recorder.last(globalConfig).equals(ConfigScopes.globalProjection(newConfig)),
                "the newer shared config is final after an in-flight profile save");
        check(recorder.last(newStores.serverConfigPath()).equals(ConfigScopes.serverProjection(newConfig)),
                "the newer per-server config is final after an in-flight profile save");

        Path catalogRaceRoot = root.resolve("catalog-in-flight");
        ProfileStoreWriteCoordinator catalogCoordinator = new ProfileStoreWriteCoordinator();
        StoreRecorder catalogRecorder = new StoreRecorder();
        Path sharedCatalog = catalogRaceRoot.resolve("scope/catalog.json");
        ControlledOperations oldCatalogStores = new ControlledOperations(
                catalogRaceRoot.resolve("profile-a/config.json"),
                catalogRaceRoot.resolve("global/config.json"),
                catalogRaceRoot.resolve("profile-a/waypoints.json"),
                sharedCatalog,
                catalogRecorder,
                false,
                true
        );
        ControlledOperations newCatalogStores = new ControlledOperations(
                catalogRaceRoot.resolve("profile-b/config.json"),
                catalogRaceRoot.resolve("global/config.json"),
                catalogRaceRoot.resolve("profile-b/waypoints.json"),
                sharedCatalog,
                catalogRecorder,
                false,
                false
        );
        CoalescingProfileWriter oldCatalogWriter = new CoalescingProfileWriter(
                oldCatalogStores,
                catalogCoordinator,
                new SessionDiagnostics()
        );
        CoalescingProfileWriter newCatalogWriter = new CoalescingProfileWriter(
                newCatalogStores,
                catalogCoordinator,
                new SessionDiagnostics()
        );
        ProfileCatalog oldCatalog = catalog("Old in flight");
        ProfileCatalog newCatalog = catalog("New final");
        check(oldCatalogWriter.saveCatalog(oldCatalog), "old catalog writer accepts its in-flight value");
        oldCatalogStores.awaitCatalogEntered();
        check(newCatalogWriter.saveCatalog(newCatalog), "new catalog revision is accepted during old catalog I/O");
        oldCatalogWriter.close();
        newCatalogWriter.close();
        oldCatalogStores.releaseCatalog();
        check(oldCatalogWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "old catalog writer terminates after release");
        check(newCatalogWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "new catalog writer terminates after serialized save");
        check(catalogRecorder.values(sharedCatalog).equals(List.of(oldCatalog, newCatalog)),
                "same-path serialization makes the newer catalog revision final");
    }

    private static void verifyFailureDoesNotPoisonGate(Path root) throws Exception {
        ProfileStoreWriteCoordinator coordinator = new ProfileStoreWriteCoordinator();
        Path failingPath = root.resolve("future-schema/config.json");
        ProfileStoreWriteCoordinator.Ticket failing = coordinator.reserve(failingPath);
        try {
            coordinator.saveIfLatest(failing, () -> {
                throw new UnsupportedDataVersionException("config", 99, 1);
            });
            throw new AssertionError("Future-schema fixture must fail");
        } catch (UnsupportedDataVersionException expected) {
            checks++;
        }

        ProfileStoreWriteCoordinator.Ticket recovered = coordinator.reserve(failingPath);
        CopyOnWriteArrayList<String> writes = new CopyOnWriteArrayList<>();
        check(coordinator.saveIfLatest(recovered, () -> writes.add("new")),
                "a failed save releases the gate for a later revision");
        check(writes.equals(List.of("new")), "later revision executes exactly once after failure");
        check(!coordinator.saveIfLatest(failing, () -> writes.add("stale")),
                "a failed older revision cannot be replayed after a newer reservation");
        check(writes.equals(List.of("new")), "stale action remains side-effect free");

        Path independentPath = root.resolve("other/catalog.json");
        ProfileStoreWriteCoordinator.Ticket independent = coordinator.reserve(independentPath);
        coordinator.reserve(failingPath);
        check(coordinator.saveIfLatest(independent, () -> writes.add("independent")),
                "revisions on different normalized store paths remain independent");
        check(coordinator.trackedStoreCount() == 2, "coordinator tracks one channel per normalized path");
    }

    private static void verifyConfigTransactionOrderAndRuntimeSurvival(Path root) throws Exception {
        ProfileStoreWriteCoordinator coordinator = new ProfileStoreWriteCoordinator();
        StoreRecorder recorder = new StoreRecorder();
        ControlledOperations stores = new ControlledOperations(
                root.resolve("profile/config.json"),
                root.resolve("global/config.json"),
                root.resolve("profile/waypoints.json"),
                root.resolve("scope/catalog.json"),
                recorder,
                false,
                false
        );
        CoalescingProfileWriter writer = new CoalescingProfileWriter(
                stores, coordinator, new SessionDiagnostics()
        );
        MapConfig config = MapConfig.defaults().withRadarRangeBlocks(80);
        CoalescingProfileWriter.ConfigSaveReceipt receipt = writer.saveConfigWithReceipt(config);
        writer.close();
        check(writer.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "transaction-order writer drains");
        check(receipt.accepted() && receipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.ConfigPersistence.COMMITTED,
                "config receipt completes only after the transaction commits");
        check(recorder.order().equals(List.of(
                        stores.configTransactionPath(),
                        stores.globalConfigPath(),
                        stores.serverConfigPath(),
                        stores.profileConfigPath(),
                        stores.configTransactionPath()
                )),
                "config transaction persists intent, authorities, legacy profile, then commit marker");

        StoreRecorder runtimeRecorder = new StoreRecorder();
        ControlledOperations runtimeStores = new ControlledOperations(
                root.resolve("runtime/profile/config.json"),
                root.resolve("runtime/global/config.json"),
                root.resolve("runtime/profile/waypoints.json"),
                root.resolve("runtime/scope/catalog.json"),
                runtimeRecorder,
                false,
                false
        );
        runtimeStores.failNextConfigTransactionWithRuntimeException();
        SessionDiagnostics diagnostics = new SessionDiagnostics();
        CoalescingProfileWriter runtimeWriter = new CoalescingProfileWriter(
                runtimeStores, new ProfileStoreWriteCoordinator(), diagnostics
        );
        CoalescingProfileWriter.ConfigSaveReceipt failed = runtimeWriter.saveConfigWithReceipt(config);
        WaypointData laterWaypoints = deathAt(90L);
        check(runtimeWriter.saveWaypoints(laterWaypoints),
                "writer accepts later data after an unchecked config-store failure");
        runtimeWriter.close();
        check(runtimeWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "writer survives an unchecked store failure and drains later slots");
        check(failed.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.ConfigPersistence.NOT_RECORDED,
                "unchecked config-store failure completes its durability receipt as failed");
        check(diagnostics.snapshot().count(SessionErrorCode.PROFILE_WRITER_RUNTIME_FAILED) == 1L,
                "unchecked store failure records a stable runtime diagnostic");
        check(runtimeRecorder.last(runtimeStores.waypointPath()).equals(laterWaypoints),
                "unchecked config-store failure never kills later waypoint persistence");
    }

    private static void verifyCatalogDurabilityReceipt(Path root) throws Exception {
        StoreRecorder recorder = new StoreRecorder();
        ControlledOperations blockedStores = new ControlledOperations(
                root.resolve("blocked/profile/config.json"),
                root.resolve("blocked/global/config.json"),
                root.resolve("blocked/profile/waypoints.json"),
                root.resolve("blocked/scope/catalog.json"),
                recorder,
                false,
                true
        );
        CoalescingProfileWriter blockedWriter = new CoalescingProfileWriter(
                blockedStores,
                new ProfileStoreWriteCoordinator(),
                new SessionDiagnostics()
        );
        ProfileCatalog durable = catalog("Durable only after release");
        CoalescingProfileWriter.CatalogSaveReceipt receipt = blockedWriter.saveCatalogWithReceipt(durable);
        blockedStores.awaitCatalogEntered();
        check(receipt.accepted(), "catalog receipt reports admission separately from durability");
        check(!receipt.completion().isDone(), "catalog receipt cannot report success while disk I/O is blocked");
        blockedStores.releaseCatalog();
        check(receipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS),
                "catalog receipt reports success only after the store returns");
        blockedWriter.close();
        check(blockedWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "catalog receipt writer terminates after durable completion");
        check(recorder.last(blockedStores.catalogPath()).equals(durable),
                "successful catalog receipt corresponds to the exact persisted snapshot");

        ControlledOperations failingStores = new ControlledOperations(
                root.resolve("failed/profile/config.json"),
                root.resolve("failed/global/config.json"),
                root.resolve("failed/profile/waypoints.json"),
                root.resolve("failed/scope/catalog.json"),
                new StoreRecorder(),
                false,
                false
        );
        failingStores.failNextCatalogWithIOException();
        SessionDiagnostics diagnostics = new SessionDiagnostics();
        CoalescingProfileWriter failingWriter = new CoalescingProfileWriter(
                failingStores,
                new ProfileStoreWriteCoordinator(),
                diagnostics
        );
        CoalescingProfileWriter.CatalogSaveReceipt failed =
                failingWriter.saveCatalogWithReceipt(catalog("Must stay invisible"));
        check(failed.accepted() && !failed.completion().get(WAIT_SECONDS, TimeUnit.SECONDS),
                "catalog I/O failure completes an admitted receipt as non-durable");
        check(diagnostics.snapshot().count(SessionErrorCode.PROFILE_CATALOG_SAVE_FAILED) == 1L,
                "catalog I/O failure records one stable diagnostic");
        check(failingWriter.flushAndAwait(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "failed catalog slot leaves the writer idle before a later action");
        ProfileCatalog later = catalog("Writer survives");
        CoalescingProfileWriter.CatalogSaveReceipt recovered = failingWriter.saveCatalogWithReceipt(later);
        check(recovered.accepted() && recovered.completion().get(WAIT_SECONDS, TimeUnit.SECONDS),
                "catalog worker remains usable after a failed durability receipt");
        failingWriter.close();
        check(failingWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "catalog failure fixture drains after recovery");
    }

    private static void verifyInFlightReceiptCoalescing(Path root) throws Exception {
        StoreRecorder configRecorder = new StoreRecorder();
        ControlledOperations configStores = new ControlledOperations(
                root.resolve("config/profile/config.json"),
                root.resolve("config/global/config.json"),
                root.resolve("config/profile/waypoints.json"),
                root.resolve("config/scope/catalog.json"),
                configRecorder,
                true,
                false
        );
        CoalescingProfileWriter configWriter = new CoalescingProfileWriter(
                configStores,
                new ProfileStoreWriteCoordinator(),
                new SessionDiagnostics()
        );
        MapConfig firstConfig = MapConfig.defaults().withRadarRangeBlocks(32);
        MapConfig latestConfig = MapConfig.defaults().withRadarRangeBlocks(96);
        CoalescingProfileWriter.ConfigSaveReceipt firstConfigReceipt =
                configWriter.saveConfigWithReceipt(firstConfig);
        configStores.awaitProfileConfigEntered();
        CoalescingProfileWriter.ConfigSaveReceipt latestConfigReceipt =
                configWriter.saveConfigWithReceipt(latestConfig);
        check(firstConfigReceipt.accepted() && latestConfigReceipt.accepted(),
                "one writer admits one in-flight and one latest pending config receipt");
        check(!latestConfigReceipt.completion().isDone() && configWriter.pendingSlots() == 1,
                "latest config receipt remains pending in exactly one bounded slot");
        configStores.releaseProfileConfig();
        check(firstConfigReceipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.ConfigPersistence.JOURNALED_PENDING,
                "superseded in-flight config reports its durable journal instead of false commit");
        check(latestConfigReceipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.ConfigPersistence.COMMITTED,
                "latest pending config receipt completes only after its transaction commits");
        configWriter.close();
        check(configWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "in-flight config receipt writer drains");
        check(configRecorder.values(configStores.profileConfigPath()).equals(List.of(
                        ConfigScopes.profileProjection(firstConfig),
                        ConfigScopes.profileProjection(latestConfig)
                )),
                "in-flight and latest config receipts preserve serialized store order");

        StoreRecorder catalogRecorder = new StoreRecorder();
        ControlledOperations catalogStores = new ControlledOperations(
                root.resolve("catalog/profile/config.json"),
                root.resolve("catalog/global/config.json"),
                root.resolve("catalog/profile/waypoints.json"),
                root.resolve("catalog/scope/catalog.json"),
                catalogRecorder,
                false,
                true
        );
        CoalescingProfileWriter catalogWriter = new CoalescingProfileWriter(
                catalogStores,
                new ProfileStoreWriteCoordinator(),
                new SessionDiagnostics()
        );
        ProfileCatalog firstCatalog = catalog("First in flight");
        ProfileCatalog latestCatalog = catalog("Latest pending");
        CoalescingProfileWriter.CatalogSaveReceipt firstCatalogReceipt =
                catalogWriter.saveCatalogWithReceipt(firstCatalog);
        catalogStores.awaitCatalogEntered();
        CoalescingProfileWriter.CatalogSaveReceipt latestCatalogReceipt =
                catalogWriter.saveCatalogWithReceipt(latestCatalog);
        check(firstCatalogReceipt.accepted() && latestCatalogReceipt.accepted(),
                "one writer admits one in-flight and one latest pending catalog receipt");
        check(!latestCatalogReceipt.completion().isDone() && catalogWriter.pendingSlots() == 1,
                "latest catalog receipt remains pending in exactly one bounded slot");
        catalogStores.releaseCatalog();
        check(firstCatalogReceipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS),
                "in-flight catalog receipt completes after its own store write");
        check(latestCatalogReceipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS),
                "latest catalog receipt completes after the pending store write");
        catalogWriter.close();
        check(catalogWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "in-flight catalog receipt writer drains");
        check(catalogRecorder.values(catalogStores.catalogPath()).equals(List.of(firstCatalog, latestCatalog)),
                "in-flight and latest catalog receipts preserve serialized store order");
    }

    private static void verifyWaypointDurabilityReceipts(Path root) throws Exception {
        StoreRecorder coalescedRecorder = new StoreRecorder();
        ControlledOperations coalescedStores = new ControlledOperations(
                root.resolve("coalesced/profile/config.json"),
                root.resolve("coalesced/global/config.json"),
                root.resolve("coalesced/profile/waypoints.json"),
                root.resolve("coalesced/scope/catalog.json"),
                coalescedRecorder,
                true,
                false
        );
        CoalescingProfileWriter coalescedWriter = new CoalescingProfileWriter(
                coalescedStores,
                new ProfileStoreWriteCoordinator(),
                new SessionDiagnostics()
        );
        CoalescingProfileWriter.ConfigSaveReceipt blockingConfig =
                coalescedWriter.saveConfigWithReceipt(MapConfig.defaults());
        coalescedStores.awaitProfileConfigEntered();

        WaypointData superseded = deathAt(101L);
        WaypointData latest = deathAt(202L);
        CoalescingProfileWriter.WaypointSaveReceipt first =
                coalescedWriter.saveWaypointsWithReceipt(superseded);
        CoalescingProfileWriter.WaypointSaveReceipt second =
                coalescedWriter.saveWaypointsWithReceipt(latest);
        check(first.accepted() && second.accepted(),
                "two pending waypoint snapshots are admitted behind unrelated blocked I/O");
        check(!first.completion().isDone() && !second.completion().isDone(),
                "coalesced waypoint receipts remain incomplete before the latest snapshot reaches storage");
        check(coalescedWriter.pendingSlots() == 1,
                "two pending waypoint snapshots share exactly one bounded latest-value slot");

        coalescedStores.releaseProfileConfig();
        check(blockingConfig.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.ConfigPersistence.COMMITTED,
                "the deterministic blocker commits before the pending waypoint slot runs");
        check(first.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.WaypointPersistence.COMMITTED
                        && second.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.WaypointPersistence.COMMITTED,
                "every receipt merged into the latest waypoint slot completes as committed");
        check(coalescedRecorder.values(coalescedStores.waypointPath()).equals(List.of(latest)),
                "coalescing persists only the latest waypoint snapshot for all merged receipts");
        coalescedWriter.close();
        check(coalescedWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "coalesced waypoint receipt writer terminates after durable completion");

        SessionDiagnostics rejectedDiagnostics = new SessionDiagnostics();
        ControlledOperations rejectedStores = new ControlledOperations(
                root.resolve("rejected/profile/config.json"),
                root.resolve("rejected/global/config.json"),
                root.resolve("rejected/profile/waypoints.json"),
                root.resolve("rejected/scope/catalog.json"),
                new StoreRecorder(),
                false,
                false
        );
        CoalescingProfileWriter rejectedWriter = new CoalescingProfileWriter(
                rejectedStores,
                new ProfileStoreWriteCoordinator(),
                rejectedDiagnostics
        );
        rejectedWriter.close();
        check(rejectedWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "closed waypoint writer reaches its terminal state before rejection is tested");
        CoalescingProfileWriter.WaypointSaveReceipt rejected =
                rejectedWriter.saveWaypointsWithReceipt(deathAt(303L));
        check(!rejected.accepted()
                        && rejected.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.WaypointPersistence.NOT_RECORDED,
                "a closed writer rejects synchronously and completes the waypoint receipt as not recorded");
        check(rejectedDiagnostics.snapshot().count(SessionErrorCode.PROFILE_WRITER_REJECTED) == 1L,
                "closed-writer waypoint rejection records one stable diagnostic");

        StoreRecorder failingRecorder = new StoreRecorder();
        ControlledOperations failingStores = new ControlledOperations(
                root.resolve("failed/profile/config.json"),
                root.resolve("failed/global/config.json"),
                root.resolve("failed/profile/waypoints.json"),
                root.resolve("failed/scope/catalog.json"),
                failingRecorder,
                false,
                false
        );
        failingStores.failNextWaypointWithIOException();
        SessionDiagnostics failingDiagnostics = new SessionDiagnostics();
        CoalescingProfileWriter failingWriter = new CoalescingProfileWriter(
                failingStores,
                new ProfileStoreWriteCoordinator(),
                failingDiagnostics
        );
        CoalescingProfileWriter.WaypointSaveReceipt failed =
                failingWriter.saveWaypointsWithReceipt(deathAt(404L));
        check(failed.accepted()
                        && failed.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.WaypointPersistence.NOT_RECORDED,
                "waypoint I/O failure completes an admitted durability receipt as not recorded");
        check(failingDiagnostics.snapshot().count(SessionErrorCode.WAYPOINT_SAVE_FAILED) == 1L,
                "waypoint I/O failure records one stable diagnostic");
        check(failingRecorder.values(failingStores.waypointPath()).isEmpty(),
                "failed waypoint I/O never records the rejected snapshot as durable");
        check(failingWriter.flushAndAwait(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "failed waypoint slot leaves the writer idle before a later retry");
        WaypointData recoveredSnapshot = deathAt(505L);
        CoalescingProfileWriter.WaypointSaveReceipt recovered =
                failingWriter.saveWaypointsWithReceipt(recoveredSnapshot);
        check(recovered.accepted()
                        && recovered.completion().get(WAIT_SECONDS, TimeUnit.SECONDS)
                        == CoalescingProfileWriter.WaypointPersistence.COMMITTED,
                "waypoint worker remains usable after an I/O failure receipt");
        check(failingRecorder.values(failingStores.waypointPath()).equals(List.of(recoveredSnapshot)),
                "the first successful retry becomes the sole durable waypoint snapshot");
        failingWriter.close();
        check(failingWriter.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "waypoint failure fixture drains after recovery");
    }

    private static void verifyJournaledConfigBlocksProfileMutation(Path root) throws Exception {
        ControlledOperations stores = new ControlledOperations(
                root.resolve("profile/config.json"),
                root.resolve("global/config.json"),
                root.resolve("profile/waypoints.json"),
                root.resolve("scope/catalog.json"),
                new StoreRecorder(),
                false,
                false
        );
        stores.failNextGlobalConfigWithIOException();
        CoalescingProfileWriter writer = new CoalescingProfileWriter(
                stores,
                new ProfileStoreWriteCoordinator(),
                new SessionDiagnostics()
        );
        ProfileMutationGate gate = new ProfileMutationGate(false);
        check(gate.tryBeginConfig(writer.configIdle()), "profile gate admits the first config transaction");
        CoalescingProfileWriter.ConfigSaveReceipt receipt = writer.saveConfigWithReceipt(
                MapConfig.defaults().withRadarRangeBlocks(48)
        );
        CoalescingProfileWriter.ConfigPersistence persistence =
                receipt.completion().get(WAIT_SECONDS, TimeUnit.SECONDS);
        check(persistence == CoalescingProfileWriter.ConfigPersistence.JOURNALED_PENDING,
                "authority failure leaves a durable pending config journal");
        gate.completeConfig(persistence);
        check(gate.durableConfigTransactionPending(),
                "profile state remembers the journaled-but-uncommitted transaction");
        check(!gate.tryBeginConfig(writer.configIdle()),
                "a pending durable journal rejects the would-be B config transaction");
        check(!gate.tryBeginProfileAction(true, writer.configIdle(), writer.catalogIdle()),
                "a pending durable journal rejects create, switch, and archive admission");
        writer.close();
        check(writer.awaitTermination(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)),
                "journal-gate writer terminates");

        ProfileMutationGate reopenedAfterReplay = new ProfileMutationGate(false);
        check(reopenedAfterReplay.tryBeginProfileAction(true, true, true),
                "only a reopened profile whose replay committed receives an unlocked gate");
        check(!reopenedAfterReplay.tryBeginConfig(true),
                "the single pending profile-action gate rejects concurrent config mutation");
        reopenedAfterReplay.completeProfileAction();
        check(reopenedAfterReplay.tryBeginConfig(true),
                "completing the sole profile action re-enables config admission");
        reopenedAfterReplay.completeConfig(CoalescingProfileWriter.ConfigPersistence.COMMITTED);
    }

    private static WaypointData deathAt(long timestamp) {
        return new WaypointData(
                List.of(),
                Optional.of(new DeathPoint("minecraft:overworld", timestamp, 64.0, 0.0, timestamp))
        );
    }

    private static ProfileCatalog catalog(String name) {
        String id = "map-11111111-2222-3333-4444-555555555555";
        return new ProfileCatalog(
                List.of(new ProfileCatalogEntry(id, name, 1L, 1L, false)),
                id
        );
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed profile-writer scenario: " + scenario);
        }
        checks++;
    }

    private static final class StoreRecorder {
        private final ConcurrentHashMap<Path, CopyOnWriteArrayList<Object>> writes = new ConcurrentHashMap<>();
        private final CopyOnWriteArrayList<Path> order = new CopyOnWriteArrayList<>();

        private void record(Path path, Object value) {
            Path normalized = path.toAbsolutePath().normalize();
            order.add(normalized);
            writes.computeIfAbsent(normalized, ignored -> new CopyOnWriteArrayList<>())
                    .add(value);
        }

        private List<Path> order() {
            return List.copyOf(order);
        }

        private List<Object> values(Path path) {
            return List.copyOf(writes.getOrDefault(
                    path.toAbsolutePath().normalize(),
                    new CopyOnWriteArrayList<>()
            ));
        }

        private Object last(Path path) {
            List<Object> values = values(path);
            if (values.isEmpty()) {
                throw new AssertionError("No recorded write for " + path.getFileName());
            }
            return values.getLast();
        }
    }

    private static final class ControlledOperations implements CoalescingProfileWriter.StoreOperations {
        private final Path profileConfigPath;
        private final Path globalConfigPath;
        private final Path serverConfigPath;
        private final Path configTransactionPath;
        private final Path waypointPath;
        private final Path catalogPath;
        private final StoreRecorder recorder;
        private final CountDownLatch profileConfigEntered;
        private final CountDownLatch releaseProfileConfig;
        private final CountDownLatch catalogEntered;
        private final CountDownLatch releaseCatalog;
        private volatile boolean failNextConfigTransactionWithRuntimeException;
        private volatile boolean failNextGlobalConfigWithIOException;
        private volatile boolean failNextWaypointWithIOException;
        private volatile boolean failNextCatalogWithIOException;
        private volatile String profileConfigRevision;
        private volatile String globalConfigRevision;
        private volatile String serverConfigRevision;

        private ControlledOperations(
                Path profileConfigPath,
                Path globalConfigPath,
                Path waypointPath,
                Path catalogPath,
                StoreRecorder recorder,
                boolean blockProfileConfig,
                boolean blockCatalog
        ) {
            this.profileConfigPath = profileConfigPath.toAbsolutePath().normalize();
            this.globalConfigPath = globalConfigPath.toAbsolutePath().normalize();
            this.serverConfigPath = this.globalConfigPath.resolveSibling("server-config.json");
            this.configTransactionPath = this.profileConfigPath.resolveSibling("config-transaction.json");
            this.waypointPath = waypointPath.toAbsolutePath().normalize();
            this.catalogPath = catalogPath.toAbsolutePath().normalize();
            this.recorder = recorder;
            this.profileConfigEntered = new CountDownLatch(blockProfileConfig ? 1 : 0);
            this.releaseProfileConfig = new CountDownLatch(blockProfileConfig ? 1 : 0);
            this.catalogEntered = new CountDownLatch(blockCatalog ? 1 : 0);
            this.releaseCatalog = new CountDownLatch(blockCatalog ? 1 : 0);
        }

        @Override
        public Path profileConfigPath() {
            return profileConfigPath;
        }

        @Override
        public Path globalConfigPath() {
            return globalConfigPath;
        }

        @Override
        public Path waypointPath() {
            return waypointPath;
        }

        @Override
        public Path serverConfigPath() {
            return serverConfigPath;
        }

        @Override
        public Path configTransactionPath() {
            return configTransactionPath;
        }

        @Override
        public Path catalogPath() {
            return catalogPath;
        }

        @Override
        public Optional<String> profileConfigRevision() {
            return Optional.ofNullable(profileConfigRevision);
        }

        @Override
        public Optional<String> globalConfigRevision() {
            return Optional.ofNullable(globalConfigRevision);
        }

        @Override
        public Optional<String> serverConfigRevision() {
            return Optional.ofNullable(serverConfigRevision);
        }

        @Override
        public void saveProfileConfig(MapConfig config, String revision) throws IOException {
            awaitIfBlocked(profileConfigEntered, releaseProfileConfig);
            recorder.record(profileConfigPath, config);
            profileConfigRevision = revision;
        }

        @Override
        public void saveGlobalConfig(MapConfig config, String revision) throws IOException {
            if (failNextGlobalConfigWithIOException) {
                failNextGlobalConfigWithIOException = false;
                throw new IOException("injected global config failure");
            }
            recorder.record(globalConfigPath, config);
            globalConfigRevision = revision;
        }

        @Override
        public void saveServerConfig(MapConfig config, String revision) {
            recorder.record(serverConfigPath, config);
            serverConfigRevision = revision;
        }

        @Override
        public void savePendingConfigTransaction(ScopedConfigTransactionStore.Transaction transaction) {
            if (failNextConfigTransactionWithRuntimeException) {
                failNextConfigTransactionWithRuntimeException = false;
                throw new IllegalStateException("injected config transaction failure");
            }
            recorder.record(configTransactionPath, "pending:" + transaction.config().hashCode());
        }

        @Override
        public void commitConfigTransaction(ScopedConfigTransactionStore.Transaction transaction) {
            recorder.record(configTransactionPath, "committed:" + transaction.config().hashCode());
        }

        @Override
        public void saveWaypoints(WaypointData waypoints) throws IOException {
            if (failNextWaypointWithIOException) {
                failNextWaypointWithIOException = false;
                throw new IOException("injected waypoint failure");
            }
            recorder.record(waypointPath, waypoints);
        }

        @Override
        public void saveCatalog(ProfileCatalog catalog) throws IOException {
            if (failNextCatalogWithIOException) {
                failNextCatalogWithIOException = false;
                throw new IOException("injected catalog failure");
            }
            awaitIfBlocked(catalogEntered, releaseCatalog);
            recorder.record(catalogPath, catalog);
        }

        private void awaitProfileConfigEntered() throws InterruptedException {
            if (!profileConfigEntered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for the profile config fixture to block");
            }
        }

        private void releaseProfileConfig() {
            releaseProfileConfig.countDown();
        }

        private void awaitCatalogEntered() throws InterruptedException {
            if (!catalogEntered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for the catalog fixture to block");
            }
        }

        private void releaseCatalog() {
            releaseCatalog.countDown();
        }

        private void failNextConfigTransactionWithRuntimeException() {
            failNextConfigTransactionWithRuntimeException = true;
        }

        private void failNextGlobalConfigWithIOException() {
            failNextGlobalConfigWithIOException = true;
        }

        private void failNextWaypointWithIOException() {
            failNextWaypointWithIOException = true;
        }

        private void failNextCatalogWithIOException() {
            failNextCatalogWithIOException = true;
        }

        private static void awaitIfBlocked(
                CountDownLatch entered,
                CountDownLatch release
        ) throws IOException {
            entered.countDown();
            try {
                if (!release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IOException("Timed out waiting for deterministic writer fixture release");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Writer fixture was interrupted", interrupted);
            }
        }
    }
}
