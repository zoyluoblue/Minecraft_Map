package com.zoyluo.minecraftmap.profile;

public record PlayerScopeIdentity(String serverId, String playerId) {
    public PlayerScopeIdentity {
        serverId = SafePathSegment.require(serverId, "serverId");
        playerId = SafePathSegment.require(playerId, "playerId");
    }
}
