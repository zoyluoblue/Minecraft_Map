package com.zoyluo.minecraftmap.pipeline;

/** Deterministic non-blocking/close checks for queued resolved-tile memory ownership. */
public final class ResolvedLoadBudgetVerification {
    private ResolvedLoadBudgetVerification() {
    }

    public static int verify() throws Exception {
        MapPipeline.ResolvedLoadBudget budget = new MapPipeline.ResolvedLoadBudget(10L);
        if (!budget.tryAcquire(6L) || budget.retainedBytes() != 6L || budget.tryAcquire(11L)) {
            throw new AssertionError("Resolved-load budget must enforce its byte ceiling");
        }
        long started = System.nanoTime();
        if (budget.tryAcquire(6L)) {
            throw new AssertionError("A saturated resolved-load budget must reject excess ownership");
        }
        if (System.nanoTime() - started > 100_000_000L) {
            throw new AssertionError("Resolved-load admission must never wait on the sole compute worker");
        }
        budget.release(6L);
        if (!budget.tryAcquire(6L) || budget.retainedBytes() != 6L) {
            throw new AssertionError("Released bytes must admit a later bounded resolved load");
        }
        budget.close();
        budget.release(6L);
        if (budget.tryAcquire(1L)) {
            throw new AssertionError("A closed resolved-load budget must reject later ownership");
        }
        return 5;
    }
}
