package com.zoyluo.minecraftmap.radar;

import java.util.LinkedHashSet;
import java.util.Set;

/** Pure checks for registry-ID radar filtering and immutable persistence semantics. */
public final class RadarFilterVerification {
    private RadarFilterVerification() {
    }

    public static void verify() {
        RadarEntityFilter defaults = RadarEntityFilter.defaults();
        expect(defaults.excludedEntityTypeIds().isEmpty(), "radar filtering defaults to all enabled");
        expect(defaults.allows(RadarEntityFilter.PLAYER_ENTITY_TYPE_ID),
                "other players are enabled by default");
        expect(defaults.allows("examplemod:crystal_beast"),
                "canonical modded living IDs are enabled safely");

        LinkedHashSet<String> source = new LinkedHashSet<>();
        source.add(RadarEntityFilter.PLAYER_ENTITY_TYPE_ID);
        source.add("examplemod:crystal_beast");
        RadarEntityFilter excluded = new RadarEntityFilter(source);
        source.clear();
        expect(excluded.excludes(RadarEntityFilter.PLAYER_ENTITY_TYPE_ID),
                "other players can be filtered independently by their stable type ID");
        expect(excluded.excludes("examplemod:crystal_beast"),
                "modded living exclusions use the same stable registry-ID semantics");
        expect(excluded.allows("minecraft:cow"), "unlisted living types remain enabled");
        expectThrows(UnsupportedOperationException.class,
                () -> excluded.excludedEntityTypeIds().add("minecraft:zombie"),
                "excluded registry IDs are immutable");

        LinkedHashSet<String> maximum = new LinkedHashSet<>();
        for (int index = 0; index < RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS; index++) {
            maximum.add("examplemod:type_" + index);
        }
        expect(new RadarEntityFilter(maximum).excludedEntityTypeIds().size()
                        == RadarEntityFilter.MAXIMUM_EXCLUDED_ENTITY_TYPE_IDS,
                "the documented exclusion-count boundary is accepted");
        maximum.add("examplemod:over_limit");
        expectThrows(IllegalArgumentException.class, () -> new RadarEntityFilter(maximum),
                "excluded registry IDs have a hard count limit");

        String prefix = "examplemod:";
        String maximumLength = prefix + "a".repeat(
                RadarEntityFilter.MAXIMUM_ENTITY_TYPE_ID_LENGTH - prefix.length()
        );
        expect(new RadarEntityFilter(Set.of(maximumLength)).excludes(maximumLength),
                "the documented registry-ID length boundary is accepted");
        expectThrows(IllegalArgumentException.class,
                () -> new RadarEntityFilter(Set.of(maximumLength + "a")),
                "registry IDs have a hard string-length limit");
        expectThrows(IllegalArgumentException.class,
                () -> new RadarEntityFilter(Set.of("player")),
                "persistence requires canonical namespace-qualified registry IDs");

        RadarPoint self = new RadarPoint(1.0D, 2.0D, 3.0D, 90.0F,
                RadarCategory.SELF, RadarPoint.SELF_ENTITY_TYPE_ID);
        expect(self.entityTypeId().isEmpty(), "SELF uses the stable empty registry-ID sentinel");
        RadarPoint modded = new RadarPoint(1.0D, 2.0D, 3.0D, 0.0F,
                RadarCategory.UNKNOWN, "examplemod:crystal_beast");
        expect(modded.entityTypeId().equals("examplemod:crystal_beast"),
                "radar points carry canonical modded registry IDs");
        expectThrows(IllegalArgumentException.class,
                () -> new RadarPoint(0.0D, 0.0D, 0.0D, 0.0F, RadarCategory.PLAYER, ""),
                "tracked living points cannot omit their registry ID");
        expectThrows(IllegalArgumentException.class,
                () -> new RadarPoint(0.0D, 0.0D, 0.0D, 0.0F,
                        RadarCategory.SELF, RadarEntityFilter.PLAYER_ENTITY_TYPE_ID),
                "SELF always uses the stable empty registry-ID sentinel");

        RadarTracker tracker = new RadarTracker();
        expect(tracker.snapshot(null, 64, false).isEmpty(), "legacy snapshot overload remains compatible");
        expect(tracker.snapshot(null, 64, false, excluded).isEmpty(),
                "filtered snapshot overload handles an absent session safely");
        expectThrows(NullPointerException.class,
                () -> tracker.snapshot(null, 64, false, null),
                "filtered snapshot rejects a missing filter");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void expectThrows(
            Class<? extends Throwable> expected,
            Runnable action,
            String message
    ) {
        try {
            action.run();
        } catch (Throwable thrown) {
            if (expected.isInstance(thrown)) {
                return;
            }
            throw new AssertionError(message + ": unexpected " + thrown.getClass().getName(), thrown);
        }
        throw new AssertionError(message + ": no exception");
    }
}
