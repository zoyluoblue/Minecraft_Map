package com.zoyluo.minecraftmap.profile;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record ProfileIdentity(String serverId, String playerId, String profileId) {
    private static final int MAX_SERVER_IDENTITY_LENGTH = 2_048;

    public ProfileIdentity {
        serverId = SafePathSegment.require(serverId, "serverId");
        playerId = SafePathSegment.require(playerId, "playerId");
        profileId = SafePathSegment.require(profileId, "profileId");
    }

    public static ProfileIdentity derive(
            InstallationSalt salt,
            String serverAddress,
            UUID playerUuid,
            String manualProfileId
    ) {
        PlayerScopeIdentity playerScope = derivePlayerScope(salt, serverAddress, playerUuid);
        return forManualProfile(salt, playerScope, manualProfileId);
    }

    public static PlayerScopeIdentity derivePlayerScope(
            InstallationSalt salt,
            String serverAddress,
            UUID playerUuid
    ) {
        Objects.requireNonNull(salt, "salt");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String normalizedServer = normalizeServerIdentity(serverAddress);
        String serverId = "s-" + hmacHex(salt, "server", normalizedServer);
        String playerId = "u-" + hmacHex(salt, "player", serverId + "\0" + playerUuid);
        return new PlayerScopeIdentity(serverId, playerId);
    }

    public static ProfileIdentity forManualProfile(
            InstallationSalt salt,
            PlayerScopeIdentity playerScope,
            String manualProfileId
    ) {
        Objects.requireNonNull(salt, "salt");
        Objects.requireNonNull(playerScope, "playerScope");
        String stableManualId = SafePathSegment.require(manualProfileId, "manualProfileId");
        String profileId = "p-" + hmacHex(
                salt,
                "profile",
                playerScope.serverId() + "\0" + playerScope.playerId() + "\0" + stableManualId
        );
        return new ProfileIdentity(playerScope.serverId(), playerScope.playerId(), profileId);
    }

    public static String newManualProfileId() {
        return "map-" + UUID.randomUUID();
    }

    private static String normalizeServerIdentity(String serverAddress) {
        Objects.requireNonNull(serverAddress, "serverAddress");
        String normalized = serverAddress.strip().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || normalized.length() > MAX_SERVER_IDENTITY_LENGTH) {
            throw new IllegalArgumentException("serverAddress is empty or too long");
        }
        for (int index = 0; index < normalized.length(); index++) {
            if (Character.isISOControl(normalized.charAt(index))) {
                throw new IllegalArgumentException("serverAddress contains control characters");
            }
        }
        return normalized;
    }

    private static String hmacHex(InstallationSalt salt, String domain, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt.copyBytes(), "HmacSHA256"));
            mac.update(("minecraft_map/" + domain + "/v1\0").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HmacSHA256 is unavailable", exception);
        }
    }
}
