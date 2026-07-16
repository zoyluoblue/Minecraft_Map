package com.zoyluo.minecraftmap.client.profile;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Persistence-independent read models consumed by the profile management UI.
 *
 * <p>Profile tokens are opaque routing values. Screens may return them to the
 * runtime bridge, but must never render, log, copy, or otherwise expose them.</p>
 */
public final class ProfileUiModel {
    public static final int MAX_PROFILES = 64;
    public static final int MAX_DISPLAY_NAME_LENGTH = 64;

    private ProfileUiModel() {
    }

    public enum Status {
        LOADING("screen.minecraft_map.profile.state.loading"),
        READY("screen.minecraft_map.profile.state.ready"),
        EMPTY("screen.minecraft_map.profile.state.empty"),
        ERROR("screen.minecraft_map.profile.state.error"),
        DISABLED("screen.minecraft_map.profile.state.disabled"),
        STALE("screen.minecraft_map.profile.state.stale"),
        SUCCESS("screen.minecraft_map.profile.state.success");

        private final String translationKey;

        Status(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    public record Message(String translationKey, List<String> arguments) {
        public Message {
            translationKey = requireTranslationKey(translationKey, "translationKey");
            Objects.requireNonNull(arguments, "arguments");
            arguments = List.copyOf(arguments);
            arguments.forEach(argument -> Objects.requireNonNull(argument, "message argument"));
        }

        public static Message of(String translationKey, String... arguments) {
            Objects.requireNonNull(arguments, "arguments");
            return new Message(translationKey, List.of(arguments));
        }
    }

    public record ActionResult(Status status, Optional<Message> message) {
        public ActionResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(message, "message");
        }

        public static ActionResult success(String translationKey, String... arguments) {
            return new ActionResult(Status.SUCCESS, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult error(String translationKey, String... arguments) {
            return new ActionResult(Status.ERROR, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult disabled(String translationKey, String... arguments) {
            return new ActionResult(Status.DISABLED, Optional.of(Message.of(translationKey, arguments)));
        }

        public static ActionResult loading(String translationKey, String... arguments) {
            return new ActionResult(Status.LOADING, Optional.of(Message.of(translationKey, arguments)));
        }
    }

    public enum ActionKind {
        CREATE,
        SWITCH,
        RENAME,
        ARCHIVE,
        UNARCHIVE
    }

    public enum ActionCompletionStatus {
        COMMITTED,
        REJECTED,
        FAILED,
        STALE
    }

    public record ActionOperation(long operationId, ActionKind kind) {
        public ActionOperation {
            if (operationId <= 0L) {
                throw new IllegalArgumentException("operationId must be positive");
            }
            Objects.requireNonNull(kind, "kind");
        }
    }

    public record ActionStart(Optional<ActionOperation> operation, ActionResult result) {
        public ActionStart {
            operation = Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(result, "result");
        }
    }

    public record ActionCompletion(
            ActionOperation operation,
            ActionCompletionStatus status,
            ActionResult result
    ) {
        public ActionCompletion {
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(result, "result");
        }
    }

    public record ActionAvailability(boolean enabled, Optional<Message> disabledReason) {
        public ActionAvailability {
            Objects.requireNonNull(disabledReason, "disabledReason");
            if (enabled && disabledReason.isPresent()) {
                throw new IllegalArgumentException("An enabled action cannot have a disabled reason");
            }
        }

        public static ActionAvailability available() {
            return new ActionAvailability(true, Optional.empty());
        }

        public static ActionAvailability disabled(String translationKey, String... arguments) {
            return new ActionAvailability(false, Optional.of(Message.of(translationKey, arguments)));
        }
    }

    public record ProfileEntryView(
            String opaqueToken,
            String displayName,
            boolean selected,
            boolean archived,
            ActionAvailability renameAction,
            ActionAvailability switchAction,
            ActionAvailability archiveAction,
            ActionAvailability unarchiveAction
    ) {
        public ProfileEntryView {
            opaqueToken = requireOpaqueToken(opaqueToken);
            displayName = requireDisplayName(displayName);
            Objects.requireNonNull(renameAction, "renameAction");
            Objects.requireNonNull(switchAction, "switchAction");
            Objects.requireNonNull(archiveAction, "archiveAction");
            Objects.requireNonNull(unarchiveAction, "unarchiveAction");
            if (selected && archived) {
                throw new IllegalArgumentException("An archived profile cannot be selected");
            }
        }
    }

    public record ProfileView(
            long revision,
            Status status,
            Optional<Message> statusMessage,
            List<ProfileEntryView> profiles,
            ActionAvailability createAction,
            Optional<ActionOperation> pendingAction
    ) {
        public ProfileView {
            if (revision < 0L) {
                throw new IllegalArgumentException("revision cannot be negative");
            }
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(statusMessage, "statusMessage");
            Objects.requireNonNull(profiles, "profiles");
            Objects.requireNonNull(createAction, "createAction");
            pendingAction = Objects.requireNonNull(pendingAction, "pendingAction");
            if (profiles.size() > MAX_PROFILES) {
                throw new IllegalArgumentException("Profile view exceeds its bounded size");
            }
            profiles = List.copyOf(profiles);
            Set<String> tokens = new HashSet<>();
            int selectedProfiles = 0;
            for (ProfileEntryView profile : profiles) {
                Objects.requireNonNull(profile, "profile");
                if (!tokens.add(profile.opaqueToken())) {
                    throw new IllegalArgumentException("Profile view contains duplicate opaque tokens");
                }
                if (profile.selected()) {
                    selectedProfiles++;
                }
            }
            if (selectedProfiles > 1) {
                throw new IllegalArgumentException("Profile view contains multiple selected profiles");
            }
        }

        public List<ProfileEntryView> activeProfiles() {
            return profiles.stream().filter(profile -> !profile.archived()).toList();
        }

        public List<ProfileEntryView> archivedProfiles() {
            return profiles.stream().filter(ProfileEntryView::archived).toList();
        }

        public Optional<ProfileEntryView> selectedProfile() {
            return profiles.stream().filter(ProfileEntryView::selected).findFirst();
        }

        public static ProfileView loading() {
            return new ProfileView(
                    0L,
                    Status.LOADING,
                    Optional.of(Message.of("screen.minecraft_map.profile.state.loading")),
                    List.of(),
                    ActionAvailability.disabled("screen.minecraft_map.profile.action.disabled.loading"),
                    Optional.empty()
            );
        }

        public static ProfileView error(String translationKey) {
            return new ProfileView(
                    0L,
                    Status.ERROR,
                    Optional.of(Message.of(translationKey)),
                    List.of(),
                    ActionAvailability.disabled("screen.minecraft_map.profile.action.disabled.error"),
                    Optional.empty()
            );
        }
    }

    private static String requireTranslationKey(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > 192) {
            throw new IllegalArgumentException(field + " is invalid");
        }
        return value;
    }

    private static String requireOpaqueToken(String value) {
        Objects.requireNonNull(value, "opaqueToken");
        if (value.isBlank() || value.length() > 256) {
            throw new IllegalArgumentException("opaqueToken is invalid");
        }
        return value;
    }

    private static String requireDisplayName(String value) {
        Objects.requireNonNull(value, "displayName");
        if (value.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("displayName exceeds the supported length");
        }
        value.codePoints().forEach(codePoint -> {
            if (Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException("displayName contains control characters");
            }
        });
        return value;
    }
}
