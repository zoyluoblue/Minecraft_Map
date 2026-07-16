package com.zoyluo.minecraftmap.client.runtime;

import com.zoyluo.minecraftmap.client.ui.MapUiModel;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Verifies that asynchronous waypoint completions can only be consumed by their operation ID. */
public final class WaypointOperationOwnershipVerification {
    private WaypointOperationOwnershipVerification() {
    }

    public static int verify() {
        int checks = 0;
        MapUiModel.WaypointMutationResult first = result(
                41L,
                MapUiModel.WaypointMutationKind.CREATE,
                MapUiModel.WaypointMutationDurability.COMMITTED
        );
        MapUiModel.WaypointMutationResult second = result(
                42L,
                MapUiModel.WaypointMutationKind.DELETE,
                MapUiModel.WaypointMutationDurability.NOT_RECORDED
        );
        Map<Long, MapUiModel.WaypointMutationResult> results = new LinkedHashMap<>();
        results.put(first.operation().operationId(), first);
        results.put(second.operation().operationId(), second);

        check(RuntimeMapController.consumeOwnedWaypointMutationResult(results, 999L).isEmpty(),
                "an unrelated operation ID cannot consume any waypoint completion");
        checks++;
        check(results.size() == 2 && results.get(41L) == first && results.get(42L) == second,
                "a failed ownership lookup leaves every pending completion untouched");
        checks++;

        Optional<MapUiModel.WaypointMutationResult> consumedFirst =
                RuntimeMapController.consumeOwnedWaypointMutationResult(results, 41L);
        check(consumedFirst.equals(Optional.of(first)),
                "the matching operation ID consumes its exact waypoint completion");
        checks++;
        check(results.size() == 1 && results.get(42L) == second && !results.containsKey(41L),
                "consuming one operation cannot remove a different operation's completion");
        checks++;
        check(RuntimeMapController.consumeOwnedWaypointMutationResult(results, 41L).isEmpty(),
                "a waypoint completion cannot be consumed twice by the same operation ID");
        checks++;

        check(RuntimeMapController.consumeOwnedWaypointMutationResult(results, 42L).equals(Optional.of(second))
                        && results.isEmpty(),
                "the remaining owner can still consume its own completion after another result was removed");
        checks++;
        return checks;
    }

    private static MapUiModel.WaypointMutationResult result(
            long operationId,
            MapUiModel.WaypointMutationKind kind,
            MapUiModel.WaypointMutationDurability durability
    ) {
        return new MapUiModel.WaypointMutationResult(
                new MapUiModel.WaypointMutationOperation(operationId, kind),
                durability,
                MapUiModel.ActionResult.success("screen.minecraft_map.success.waypoint_updated")
        );
    }

    private static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("Failed waypoint-operation scenario: " + scenario);
        }
    }
}
