package com.zoyluo.minecraftmap.radar;

import net.minecraft.entity.EntityType;
import net.minecraft.entity.attribute.DefaultAttributeRegistry;
import net.minecraft.registry.Registries;

import java.util.List;

/**
 * Registry-backed catalog of entity types that can enter the living-entity radar pipeline.
 *
 * <p>{@link EntityType#getBaseClass()} cannot identify a type's concrete entity class: in
 * Minecraft 1.21.3 it is the exact-type-filter base and always returns the general entity class.
 * Every valid living entity type instead owns a default attribute definition. Fabric's supported
 * registration API writes Mod-added living attributes into the same registry, so this predicate
 * covers vanilla and correctly registered Mod entity types without constructing entities or
 * reading the current world.</p>
 */
public final class RadarEntityCatalog {
    private RadarEntityCatalog() {
    }

    /** Returns a fresh post-initialization snapshot in registry order. */
    public static List<EntityType<?>> supportedTypes() {
        return Registries.ENTITY_TYPE.stream()
                .filter(DefaultAttributeRegistry::hasDefinitionFor)
                .toList();
    }
}
