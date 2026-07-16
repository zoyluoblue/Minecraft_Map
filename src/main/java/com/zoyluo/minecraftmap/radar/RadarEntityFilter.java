package com.zoyluo.minecraftmap.radar;

import net.minecraft.util.Identifier;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable radar visibility policy.
 *
 * <p>Persistence stores only {@link #excludedEntityTypeIds()} as canonical entity-type registry
 * IDs. An empty set means every tracked living entity type is enabled. The local player's SELF
 * point is not an entity-type candidate and is therefore never excluded by this model.</p>
 */
public record RadarEntityFilter(Set<String> excludedEntityTypeIds) {
    public static final int MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS = 512;
    public static final int MAXIMUM_ENTITY_TYPE_ID_LENGTH = 256;
    public static final String PLAYER_ENTITY_TYPE_ID = "minecraft:player";

    private static final RadarEntityFilter DEFAULTS = new RadarEntityFilter(Set.of());

    public RadarEntityFilter {
        Objects.requireNonNull(excludedEntityTypeIds, "excludedEntityTypeIds");
        if (excludedEntityTypeIds.size() > MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS) {
            throw new IllegalArgumentException("Excluded entity-type count exceeds the supported limit");
        }
        LinkedHashSet<String> validated = new LinkedHashSet<>(excludedEntityTypeIds.size());
        for (String entityTypeId : excludedEntityTypeIds) {
            validated.add(requireCanonicalRegistryId(entityTypeId));
        }
        excludedEntityTypeIds = Collections.unmodifiableSet(validated);
    }

    public static RadarEntityFilter defaults() {
        return DEFAULTS;
    }

    public boolean allows(String entityTypeId) {
        return !excludedEntityTypeIds.contains(Objects.requireNonNull(entityTypeId, "entityTypeId"));
    }

    public boolean excludes(String entityTypeId) {
        return excludedEntityTypeIds.contains(Objects.requireNonNull(entityTypeId, "entityTypeId"));
    }

    static String requireCanonicalRegistryId(String value) {
        Objects.requireNonNull(value, "entityTypeId");
        if (value.isEmpty() || value.length() > MAXIMUM_ENTITY_TYPE_ID_LENGTH) {
            throw new IllegalArgumentException("Entity-type registry ID length is outside the supported limit");
        }
        Identifier parsed = Identifier.tryParse(value);
        if (parsed == null || !parsed.toString().equals(value)) {
            throw new IllegalArgumentException("Entity-type registry ID must be canonical: " + value);
        }
        return value;
    }
}
