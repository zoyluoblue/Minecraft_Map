package com.zoyluo.minecraftmap.client.profile;

import java.util.Objects;
import java.util.Optional;

/**
 * Runtime boundary used by the profile management screen.
 *
 * <p>The bridge owns persistence, session invalidation, and exception mapping.
 * Data-layer failures must be returned as stable translation keys; raw paths,
 * server identities, UUIDs, opaque profile tokens, and exception messages must
 * never be placed in player-visible messages.</p>
 */
public interface ProfileUiController {
    ProfileUiModel.ProfileView profileView();

    /**
     * Creates a profile. A blank display name requests the translated default
     * profile label and must not be persisted as a localized string.
     */
    default ProfileUiModel.ActionStart createProfile(String displayName) {
        Objects.requireNonNull(displayName, "displayName");
        return unavailableStart();
    }

    default ProfileUiModel.ActionStart renameProfile(String opaqueToken, String displayName) {
        Objects.requireNonNull(opaqueToken, "opaqueToken");
        Objects.requireNonNull(displayName, "displayName");
        return unavailableStart();
    }

    /**
     * Switches the runtime session to the requested profile. A success result
     * means stale work has been invalidated and the parent map may be reopened.
     */
    default ProfileUiModel.ActionStart switchProfile(String opaqueToken) {
        Objects.requireNonNull(opaqueToken, "opaqueToken");
        return unavailableStart();
    }

    /** Archives metadata only; implementations must not delete map data. */
    default ProfileUiModel.ActionStart archiveProfile(String opaqueToken) {
        Objects.requireNonNull(opaqueToken, "opaqueToken");
        return unavailableStart();
    }

    default ProfileUiModel.ActionStart unarchiveProfile(String opaqueToken) {
        Objects.requireNonNull(opaqueToken, "opaqueToken");
        return unavailableStart();
    }

    default Optional<ProfileUiModel.ActionCompletion> consumeProfileActionResult(long operationId) {
        return Optional.empty();
    }

    /**
     * Claims the newest unconsumed completion after its original screen detached. The claimant
     * may present the result, but must not inherit operation-specific navigation such as closing
     * a parent screen after an old SWITCH.
     */
    default Optional<ProfileUiModel.ActionCompletion> claimLatestProfileActionResult() {
        return Optional.empty();
    }

    /** Opens the guarded rebuild confirmation when both persisted copies are unreadable. */
    default ProfileUiModel.ActionResult requestProfileDataRecovery() {
        return unavailable();
    }

    /** Retries a failed session open instead of merely refreshing the same presentation snapshot. */
    default ProfileUiModel.ActionResult retryProfileLoad() {
        return unavailable();
    }

    default boolean recoveryRequired() {
        return false;
    }

    private static ProfileUiModel.ActionResult unavailable() {
        return ProfileUiModel.ActionResult.disabled(
                "screen.minecraft_map.profile.error.bridge_unavailable"
        );
    }

    private static ProfileUiModel.ActionStart unavailableStart() {
        return new ProfileUiModel.ActionStart(Optional.empty(), unavailable());
    }
}
