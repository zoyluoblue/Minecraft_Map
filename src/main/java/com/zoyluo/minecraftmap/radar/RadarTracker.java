package com.zoyluo.minecraftmap.radar;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Angerable;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.PassiveEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Ephemeral client-tracking view. This class deliberately has no persistence API.
 */
public final class RadarTracker {
    private static final int MAXIMUM_TRACKED_LIVING = 4_096;

    private final Set<Entity> tracked = new LinkedHashSet<>();
    private long droppedEntities;

    public void onEntityLoaded(Entity entity) {
        if (entity instanceof LivingEntity living && !(entity instanceof ClientPlayerEntity)) {
            if (!tracked.contains(entity) && tracked.size() >= MAXIMUM_TRACKED_LIVING) {
                var oldest = tracked.iterator();
                if (oldest.hasNext()) {
                    oldest.next();
                    oldest.remove();
                    droppedEntities++;
                }
            }
            tracked.add(living);
        }
    }

    public void onEntityUnloaded(Entity entity) {
        tracked.remove(entity);
    }

    public void clear() {
        tracked.clear();
        droppedEntities = 0L;
    }

    public List<RadarPoint> snapshot(ClientPlayerEntity self, int configuredRange, boolean fairPlay) {
        return snapshot(self, configuredRange, fairPlay, RadarEntityFilter.defaults());
    }

    public List<RadarPoint> snapshot(
            ClientPlayerEntity self,
            int configuredRange,
            boolean fairPlay,
            RadarEntityFilter filter
    ) {
        Objects.requireNonNull(filter, "filter");
        if (self == null) {
            return List.of();
        }
        int range = Math.max(16, Math.min(128, configuredRange));
        List<RadarPoint> points = new ArrayList<>();
        points.add(new RadarPoint(
                self.getX(),
                self.getY(),
                self.getZ(),
                self.getYaw(),
                RadarCategory.SELF,
                RadarPoint.SELF_ENTITY_TYPE_ID
        ));
        if (fairPlay) {
            return List.copyOf(points);
        }

        Vec3d origin = self.getPos();
        double maximumSquared = (double) range * range;
        tracked.removeIf(entity -> entity.isRemoved()
                || (entity instanceof LivingEntity living && !living.isAlive()));
        for (Entity entity : tracked) {
            if (entity.getWorld() != self.getWorld() || entity.squaredDistanceTo(origin) > maximumSquared) {
                continue;
            }
            LivingEntity living = (LivingEntity) entity;
            String entityTypeId = stableEntityTypeId(living.getType());
            if (entityTypeId == null || !filter.allows(entityTypeId)) {
                continue;
            }
            points.add(new RadarPoint(
                    living.getX(),
                    living.getY(),
                    living.getZ(),
                    living.getYaw(),
                    classify(living, self),
                    entityTypeId
            ));
        }
        return List.copyOf(points);
    }

    public int trackedLivingCount() {
        return tracked.size();
    }

    public long droppedEntities() {
        return droppedEntities;
    }

    /** Returns the canonical stable registry ID, or {@code null} for an unregistered type. */
    static String stableEntityTypeId(EntityType<?> entityType) {
        return Registries.ENTITY_TYPE
                .getKey(Objects.requireNonNull(entityType, "entityType"))
                .map(key -> key.getValue().toString())
                .orElse(null);
    }

    private static RadarCategory classify(LivingEntity entity, PlayerEntity self) {
        // Angerable mobs are neutral while calm and become hostile when their client-visible
        // anger target is this player (or when anger has no specific target). Classification is
        // recomputed for every radar refresh so bees, wolves, piglins, and similar mobs can change.
        Angerable angerable = entity instanceof Angerable value ? value : null;
        boolean angryAtSelfOrUniversal = angerable != null
                && angerable.hasAngerTime()
                && (angerable.getAngryAt() == null || angerable.getAngryAt().equals(self.getUuid()));
        return classifySignals(
                entity instanceof PlayerEntity,
                angerable != null,
                angryAtSelfOrUniversal,
                entity instanceof HostileEntity,
                entity instanceof AnimalEntity,
                entity instanceof PassiveEntity,
                entity.getType().getSpawnGroup().isPeaceful()
        );
    }

    static RadarCategory classifySignals(
            boolean player,
            boolean angerable,
            boolean angryAtSelfOrUniversal,
            boolean hostile,
            boolean animal,
            boolean passive,
            boolean peacefulSpawnGroup
    ) {
        if (player) {
            return RadarCategory.PLAYER;
        }
        if (angerable) {
            return angryAtSelfOrUniversal ? RadarCategory.HOSTILE : RadarCategory.NEUTRAL;
        }
        if (hostile) {
            return RadarCategory.HOSTILE;
        }
        if (animal) {
            return RadarCategory.FRIENDLY;
        }
        if (passive || peacefulSpawnGroup) {
            return RadarCategory.NEUTRAL;
        }
        return RadarCategory.UNKNOWN;
    }
}
