package com.zoyluo.minecraftmap.session;

import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.Waypoint;
import com.zoyluo.minecraftmap.waypoint.WaypointData;
import com.zoyluo.minecraftmap.waypoint.WaypointService;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Deterministic state-machine and memento checks for asynchronous waypoint persistence. */
public final class WaypointPersistenceVerification {
    private static int checks;

    private WaypointPersistenceVerification() {
    }

    public static int verify() {
        checks = 0;
        verifySingleFlightRequiresRollbackBeforeReentry();
        verifyCopyPreservesExistingUndoAcrossFailureSimulation();
        verifyNoOpCandidateCannotDamageExistingUndo();
        verifyQueuedDeathSlotIsBoundedAndNewestWins();
        verifyQueuedDeathProfileHandoffTiming();
        return checks;
    }

    private static void verifySingleFlightRequiresRollbackBeforeReentry() {
        MapClientSession.WaypointMutationGate gate = new MapClientSession.WaypointMutationGate();
        check(!gate.tryBegin(false, false),
                "a busy waypoint writer rejects mutation admission without changing gate state");
        check(!gate.pending(), "writer-busy rejection leaves the waypoint gate idle");
        check(!gate.tryBegin(true, true),
                "an in-flight profile action rejects waypoint mutation admission");
        check(!gate.pending(), "profile-action rejection leaves the waypoint gate idle");

        check(gate.tryBegin(true, false), "an idle writer admits exactly one waypoint mutation");
        check(gate.pending() && !gate.rollbackRequired(),
                "an admitted mutation remains in the writing phase until its receipt completes");
        check(!gate.tryBegin(true, false), "a second waypoint mutation is rejected while writing");

        gate.complete(CoalescingProfileWriter.WaypointPersistence.NOT_RECORDED);
        check(gate.pending() && gate.rollbackRequired(),
                "a not-recorded receipt keeps the gate locked in rollback-required state");
        check(!gate.tryBegin(true, false),
                "a newer waypoint mutation cannot pass a failed optimistic mutation before rollback");
        gate.rollbackComplete();
        check(!gate.pending(), "completing rollback returns the waypoint gate to idle");

        check(gate.tryBegin(true, false), "the gate admits a new mutation after rollback completes");
        gate.complete(CoalescingProfileWriter.WaypointPersistence.COMMITTED);
        check(!gate.pending() && !gate.rollbackRequired(),
                "a committed receipt returns directly to idle without requiring rollback");
    }

    private static void verifyCopyPreservesExistingUndoAcrossFailureSimulation() {
        Waypoint first = waypoint("11111111-1111-1111-1111-111111111111", "First", 1.0);
        Waypoint second = waypoint("22222222-2222-2222-2222-222222222222", "Second", 2.0);
        Waypoint optimistic = waypoint("33333333-3333-3333-3333-333333333333", "Optimistic", 3.0);
        WaypointService durableAuthority = serviceWith(first, second);

        check(durableAuthority.batchDelete(Set.of(first.id())) == 1,
                "fixture creates one panel-scoped delete memento before the optimistic mutation");
        WaypointData beforeOptimisticMutation = durableAuthority.snapshot();
        check(durableAuthority.hasUndo(), "the durable authority owns an existing undo memento");

        WaypointService optimisticAuthority = durableAuthority.copyPreservingUndo();
        check(optimisticAuthority.hasUndo(), "the independent mutation authority receives the existing memento");
        optimisticAuthority.put(optimistic);
        check(!optimisticAuthority.hasUndo(),
                "a real optimistic edit clears only the candidate authority's panel undo state");
        check(durableAuthority.snapshot().equals(beforeOptimisticMutation),
                "a candidate edit cannot mutate the pre-write authority selected for rollback");
        check(durableAuthority.hasUndo(),
                "simulating NOT_RECORDED by retaining the previous authority preserves its exact memento");

        check(durableAuthority.undoLastBatch(),
                "the preserved memento remains executable after the failed optimistic mutation");
        check(durableAuthority.snapshot().waypoints().equals(List.of(first, second)),
                "executing preserved undo restores the complete pre-delete waypoint order");
    }

    private static void verifyNoOpCandidateCannotDamageExistingUndo() {
        Waypoint first = waypoint("44444444-4444-4444-4444-444444444444", "No-op first", 4.0);
        Waypoint second = waypoint("55555555-5555-5555-5555-555555555555", "No-op second", 5.0);
        WaypointService authority = serviceWith(first, second);
        check(authority.batchDelete(Set.of(first.id())) == 1,
                "no-op fixture creates one existing undo memento");
        WaypointData expectedCurrent = authority.snapshot();

        WaypointService candidate = authority.copyPreservingUndo();
        int changed = candidate.batchSetVisible(Set.of(second.id()), second.visible());
        check(changed == 0 && candidate.snapshot().equals(expectedCurrent),
                "a no-op mutation leaves the candidate snapshot byte-for-byte equivalent");
        check(candidate.hasUndo() && authority.hasUndo(),
                "a no-op candidate preserves both its copied memento and the previous authority's memento");
        check(authority.undoLastBatch(),
                "discarding a no-op candidate leaves the previous authority's undo executable");
        check(authority.snapshot().waypoints().equals(List.of(first, second)),
                "undo after a discarded no-op candidate restores the original waypoint set");
    }

    private static void verifyQueuedDeathSlotIsBoundedAndNewestWins() {
        MapClientSession.QueuedDeathSlot slot = new MapClientSession.QueuedDeathSlot();
        MapClientSession.WaypointMutationGate gate = new MapClientSession.WaypointMutationGate();
        DeathPoint older = deathAt(100L, 10.0);
        DeathPoint newest = deathAt(200L, 20.0);

        check(slot.isEmpty(), "the automatic death-point slot starts empty");
        check(gate.tryBegin(true, false), "a foreground mutation occupies the shared waypoint gate");
        slot.offer(older);
        check(!slot.isEmpty(), "a death observed during foreground persistence remains queued");
        check(!gate.tryBegin(true, false),
                "the queued automatic mutation cannot start while a foreground write is active");

        gate.complete(CoalescingProfileWriter.WaypointPersistence.NOT_RECORDED);
        check(gate.rollbackRequired() && !gate.tryBegin(true, false),
                "the newest queued death remains blocked until failed foreground state rolls back");
        check(!slot.isEmpty(), "rollback-required state never drops the bounded death point");
        gate.rollbackComplete();
        check(gate.tryBegin(true, false),
                "the queued automatic mutation becomes admissible after rollback completes");
        gate.complete(CoalescingProfileWriter.WaypointPersistence.COMMITTED);

        DeathPoint firstAttempt = slot.beginAttempt().orElseThrow();
        check(firstAttempt.equals(older) && slot.beginAttempt().isEmpty(),
                "one queued death permits exactly one owned persistence attempt at a time");
        slot.completeAttempt(firstAttempt, false);
        DeathPoint retry = slot.beginAttempt().orElseThrow();
        check(retry.equals(older),
                "a failed death-point write remains queued and retries the same value when no newer death exists");

        slot.offer(newest);
        slot.completeAttempt(retry, false);
        DeathPoint newestAfterFailure = slot.beginAttempt().orElseThrow();
        check(newestAfterFailure.equals(newest),
                "a newer death replaces the failed attempted value in the bounded newest-wins slot");
        slot.completeAttempt(newestAfterFailure, true);
        check(slot.isEmpty(), "committing the current newest death clears the one-entry queue");

        MapClientSession.QueuedDeathSlot staleCommitSlot = new MapClientSession.QueuedDeathSlot();
        staleCommitSlot.offer(older);
        DeathPoint staleAttempt = staleCommitSlot.beginAttempt().orElseThrow();
        staleCommitSlot.offer(newest);
        staleCommitSlot.completeAttempt(staleAttempt, true);
        check(!staleCommitSlot.isEmpty()
                        && staleCommitSlot.beginAttempt().equals(Optional.of(newest)),
                "committing an older in-flight death cannot erase a newer queued death");
        staleCommitSlot.completeAttempt(newest, true);
        check(staleCommitSlot.isEmpty(),
                "the newer death clears only after its own owned attempt commits");

        MapClientSession.QueuedDeathSlot backoffSlot = new MapClientSession.QueuedDeathSlot();
        backoffSlot.offer(older);
        DeathPoint firstFailure = backoffSlot.beginAttempt().orElseThrow();
        backoffSlot.completeAttempt(firstFailure, false);
        DeathPoint immediateRetry = backoffSlot.beginAttempt().orElseThrow();
        backoffSlot.completeAttempt(immediateRetry, false);
        check(backoffSlot.beginAttempt().isEmpty(),
                "a repeated disk failure inserts a bounded retry delay instead of writing every tick");
        check(backoffSlot.beginAttempt().equals(Optional.of(older)),
                "the bounded delay expires without dropping the queued death point");
    }

    private static void verifyQueuedDeathProfileHandoffTiming() {
        DeathEdgeTracker commitEdge = new DeathEdgeTracker();
        commitEdge.reset(false);
        check(MapClientSession.observeDeathBeforeVolatileReset(commitEdge, true),
                "a profile commit observes an alive-to-dead edge before volatile state is reset");
        check(!MapClientSession.observeDeathBeforeVolatileReset(commitEdge, true),
                "the same dead state cannot enqueue a duplicate during profile commit");

        DeathPoint duringFailedSwitch = deathAt(300L, 30.0);
        MapClientSession.QueuedDeathSlot failedSource = new MapClientSession.QueuedDeathSlot();
        MapClientSession.QueuedDeathSlot failedTarget = new MapClientSession.QueuedDeathSlot();
        failedSource.offer(duringFailedSwitch);

        // A failed/stale profile action never invokes the commit-point handoff.
        check(failedTarget.isEmpty()
                        && failedSource.beginAttempt().equals(Optional.of(duringFailedSwitch)),
                "a failed profile swap leaves the death queued on the still-active old profile");
        failedSource.completeAttempt(duringFailedSwitch, true);

        DeathPoint duringCommittedSwitch = deathAt(400L, 40.0);
        MapClientSession.QueuedDeathSlot committedSource = new MapClientSession.QueuedDeathSlot();
        MapClientSession.QueuedDeathSlot committedTarget = new MapClientSession.QueuedDeathSlot();
        committedSource.offer(deathAt(350L, 35.0));
        committedSource.offer(duringCommittedSwitch);
        committedSource.handoffLatestTo(committedTarget, Optional.of(deathAt(250L, 25.0)));
        check(committedSource.isEmpty()
                        && committedTarget.beginAttempt().equals(Optional.of(duringCommittedSwitch)),
                "a committed profile swap transfers only its newest queued death to the new profile");
        committedTarget.completeAttempt(duringCommittedSwitch, true);

        DeathPoint staleRetry = deathAt(500L, 50.0);
        DeathPoint newerTargetDeath = deathAt(600L, 60.0);
        MapClientSession.QueuedDeathSlot staleSource = new MapClientSession.QueuedDeathSlot();
        MapClientSession.QueuedDeathSlot newestTarget = new MapClientSession.QueuedDeathSlot();
        staleSource.offer(staleRetry);
        DeathPoint failedAttempt = staleSource.beginAttempt().orElseThrow();
        staleSource.completeAttempt(failedAttempt, false);
        staleSource.handoffLatestTo(newestTarget, Optional.of(newerTargetDeath));
        check(staleSource.isEmpty() && newestTarget.isEmpty(),
                "an old-profile retry cannot overwrite a newer death already persisted by the new profile");
    }

    private static WaypointService serviceWith(Waypoint... waypoints) {
        return new WaypointService(new WaypointData(List.of(waypoints), Optional.empty()));
    }

    private static Waypoint waypoint(String id, String name, double coordinate) {
        return new Waypoint(
                UUID.fromString(id),
                name,
                0x55AAFF,
                "minecraft_map:marker",
                WaypointService.GENERAL_GROUP,
                "minecraft:overworld",
                coordinate,
                64.0,
                -coordinate,
                true,
                false,
                1_000L + (long) coordinate
        );
    }

    private static DeathPoint deathAt(long timestamp, double coordinate) {
        return new DeathPoint(
                "minecraft:overworld",
                coordinate,
                64.0,
                -coordinate,
                timestamp
        );
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed waypoint-persistence scenario: " + scenario);
        }
        checks++;
    }
}
