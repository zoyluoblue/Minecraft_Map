package com.zoyluo.minecraftmap.client.runtime;

import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.diagnostics.SessionErrorCode;
import com.zoyluo.minecraftmap.map.MapLayer;

import java.util.List;
import java.util.Optional;

/** Regression checks for translating stable diagnostic codes into player-facing status. */
public final class RuntimeStatusVerification {
    private RuntimeStatusVerification() {
    }

    public static void verify() {
        expect(!RuntimeMapController.hasActualSessionError(""),
                "A blank legacy value must not report a degraded session");
        expect(!RuntimeMapController.hasActualSessionError(SessionErrorCode.NONE.stableCode()),
                "MMAP_NONE must remain the no-error sentinel");
        expect(RuntimeMapController.hasActualSessionError(SessionErrorCode.TILE_IO_FAILED.stableCode()),
                "A real stable error code must still report a degraded session");
        verifyAutomaticLayerPresentation();
    }

    private static void verifyAutomaticLayerPresentation() {
        List<MapUiModel.LayerOption> surface = RuntimeMapController.automaticLayerOptions(MapLayer.surface());
        expect(surface.size() == 1
                        && surface.getFirst().selected()
                        && !surface.getFirst().enabled()
                        && surface.getFirst().selection().mode() == MapUiModel.LayerSelectionMode.SURFACE,
                "Surface presentation must expose one selected, non-interactive automatic layer");

        MapLayer caveLayer = MapLayer.caveAt(19);
        List<MapUiModel.LayerOption> cave = RuntimeMapController.automaticLayerOptions(caveLayer);
        expect(cave.size() == 1
                        && cave.getFirst().selected()
                        && !cave.getFirst().enabled()
                        && cave.getFirst().layer().equals(caveLayer)
                        && cave.getFirst().selection().mode() == MapUiModel.LayerSelectionMode.FOLLOW_PLAYER
                        && cave.getFirst().disabledReasonKey()
                        .filter("screen.minecraft_map.layer.disabled.automatic"::equals)
                        .isPresent(),
                "Cave presentation must expose only the current automatic height band");
        expect(RuntimeMapController.presentedLayer(
                        Optional.of(caveLayer),
                        true,
                        Optional.of(MapLayer.surface())
                ).equals(caveLayer),
                "The active full-screen map must use the session's authoritative automatic layer");
        expect(RuntimeMapController.presentedLayer(
                        Optional.of(MapLayer.surface()),
                        false,
                        Optional.of(caveLayer)
                ).equals(caveLayer),
                "Off-dimension browsing must use the last observed automatic layer");
        expect(RuntimeMapController.presentedLayer(Optional.empty(), false, Optional.empty())
                        .equals(MapLayer.surface()),
                "Missing off-dimension history must fall back to the safe surface layer");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
