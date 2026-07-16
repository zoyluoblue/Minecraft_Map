package com.zoyluo.minecraftmap.radar;

import java.util.Objects;

public record RadarPoint(
        double x,
        double y,
        double z,
        float yaw,
        RadarCategory category,
        String entityTypeId
) {
    /** SELF is not a filterable tracked entity and intentionally has no registry ID. */
    public static final String SELF_ENTITY_TYPE_ID = "";

    public RadarPoint {
        category = Objects.requireNonNull(category, "category");
        entityTypeId = Objects.requireNonNull(entityTypeId, "entityTypeId");
        if (category == RadarCategory.SELF) {
            if (!entityTypeId.equals(SELF_ENTITY_TYPE_ID)) {
                throw new IllegalArgumentException("SELF must use the stable empty entity-type sentinel");
            }
        } else if (entityTypeId.equals(SELF_ENTITY_TYPE_ID)) {
            throw new IllegalArgumentException("Only SELF may omit the entity-type registry ID");
        } else {
            entityTypeId = RadarEntityFilter.requireCanonicalRegistryId(entityTypeId);
        }
    }
}
