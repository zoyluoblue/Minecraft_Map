package com.zoyluo.minecraftmap.client.runtime;

/** Deterministic token/lifecycle checks without a Minecraft runtime. */
public final class OpenPreparationGateVerification {
    private OpenPreparationGateVerification() {
    }

    public static int verify() {
        int checks = 0;
        OpenPreparationGate gate = new OpenPreparationGate();
        long first = gate.tryBegin().orElseThrow();
        checks += check(gate.active(), "first preparation becomes active");
        checks += check(gate.tryBegin().isEmpty(), "a second preparation cannot overlap");

        gate.invalidate();
        checks += check(!gate.active(), "disconnect invalidates the active preparation");
        checks += check(!gate.complete(first), "a late result cannot commit after disconnect");

        long retry = gate.tryBegin().orElseThrow();
        checks += check(retry != first, "retry receives a fresh operation token");
        checks += check(!gate.complete(first), "the prior result cannot complete the retry");
        checks += check(gate.complete(retry), "the current retry result completes exactly once");
        checks += check(!gate.complete(retry) && !gate.active(),
                "a completed result cannot be committed twice");
        return checks;
    }

    private static int check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed open-preparation scenario: " + scenario);
        }
        return 1;
    }
}
