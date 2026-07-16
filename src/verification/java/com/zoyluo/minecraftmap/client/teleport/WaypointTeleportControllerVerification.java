package com.zoyluo.minecraftmap.client.teleport;

import java.util.Locale;

/** Pure checks for the one-command coordinate serialization boundary. */
public final class WaypointTeleportControllerVerification {
    private WaypointTeleportControllerVerification() {
    }

    public static int verify() {
        int checks = 0;
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            expect(WaypointTeleportController.commandForCoordinates(12.5, -64.0, 0.125)
                            .equals("tp 12.500 -64.000 0.125"),
                    "Teleport serialization must remain locale-independent");
            checks++;
        } finally {
            Locale.setDefault(previous);
        }
        expect(WaypointTeleportController.commandForCoordinates(-30_000_000, 0, 30_000_000)
                        .equals("tp -30000000.000 0.000 30000000.000"),
                "Supported world boundaries must serialize exactly once");
        checks++;
        expectFailure(() -> WaypointTeleportController.commandForCoordinates(Double.NaN, 0, 0),
                "NaN must never reach a command");
        checks++;
        expectFailure(() -> WaypointTeleportController.commandForCoordinates(0, Double.POSITIVE_INFINITY, 0),
                "Infinity must never reach a command");
        checks++;
        expectFailure(() -> WaypointTeleportController.commandForCoordinates(30_000_000.01, 0, 0),
                "Out-of-world coordinates must never reach a command");
        checks++;
        return checks;
    }

    private static void expectFailure(Runnable action, String message) {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
