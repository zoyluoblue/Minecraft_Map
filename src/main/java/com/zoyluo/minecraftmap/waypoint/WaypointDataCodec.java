package com.zoyluo.minecraftmap.waypoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public final class WaypointDataCodec {
    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .create();

    public WaypointData decode(String json) throws IOException {
        return decode(json.getBytes(StandardCharsets.UTF_8));
    }

    public String encode(WaypointData data) {
        return new String(encodeBytes(data), StandardCharsets.UTF_8);
    }

    WaypointData decode(byte[] bytes) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IOException("Waypoint root must be an object");
            }
            JsonObject root = parsed.getAsJsonObject();
            int schemaVersion = required(root, "schemaVersion").getAsInt();
            if (schemaVersion != SCHEMA_VERSION) {
                throw new UnsupportedDataVersionException("waypoint", schemaVersion, SCHEMA_VERSION);
            }

            JsonArray array = required(root, "waypoints").getAsJsonArray();
            if (array.size() > WaypointValidation.MAX_WAYPOINTS) {
                throw new IOException("Waypoint count exceeds the supported limit");
            }
            List<Waypoint> waypoints = new ArrayList<>(array.size());
            Set<UUID> ids = new HashSet<>();
            for (JsonElement element : array) {
                Waypoint waypoint = decodeWaypoint(element.getAsJsonObject());
                if (!ids.add(waypoint.id())) {
                    throw new IOException("Waypoint file contains duplicate IDs");
                }
                waypoints.add(waypoint);
            }

            Optional<DeathPoint> latestDeath = Optional.empty();
            JsonElement deathElement = root.get("latestDeath");
            if (deathElement != null && !deathElement.isJsonNull()) {
                latestDeath = Optional.of(decodeDeath(deathElement.getAsJsonObject()));
            }

            List<WaypointGroup> customGroups = new ArrayList<>();
            JsonElement groupsElement = root.get("customGroups");
            if (groupsElement != null && !groupsElement.isJsonNull()) {
                JsonArray groups = groupsElement.getAsJsonArray();
                if (groups.size() > WaypointData.MAX_CUSTOM_GROUPS) {
                    throw new IOException("Custom group count exceeds the supported limit");
                }
                for (JsonElement element : groups) {
                    customGroups.add(decodeGroup(element.getAsJsonObject()));
                }
            }
            return new WaypointData(waypoints, latestDeath, customGroups);
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException exception) {
            throw new IOException("Waypoint JSON is invalid", exception);
        }
    }

    byte[] encodeBytes(WaypointData data) {
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        JsonArray waypoints = new JsonArray();
        for (Waypoint waypoint : data.waypoints()) {
            waypoints.add(encodeWaypoint(waypoint));
        }
        root.add("waypoints", waypoints);
        root.add("latestDeath", data.latestDeath().<JsonElement>map(this::encodeDeath).orElse(null));
        JsonArray customGroups = new JsonArray();
        for (WaypointGroup group : data.customGroups()) {
            customGroups.add(encodeGroup(group));
        }
        root.add("customGroups", customGroups);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    private Waypoint decodeWaypoint(JsonObject object) {
        return new Waypoint(
                UUID.fromString(required(object, "id").getAsString()),
                required(object, "name").getAsString(),
                required(object, "colorRgb").getAsInt(),
                required(object, "iconId").getAsString(),
                required(object, "group").getAsString(),
                required(object, "dimensionId").getAsString(),
                required(object, "x").getAsDouble(),
                required(object, "y").getAsDouble(),
                required(object, "z").getAsDouble(),
                required(object, "visible").getAsBoolean(),
                optionalBoolean(object, "favorite", false),
                required(object, "createdAtEpochMillis").getAsLong()
        );
    }

    private DeathPoint decodeDeath(JsonObject object) {
        return new DeathPoint(
                required(object, "dimensionId").getAsString(),
                required(object, "x").getAsDouble(),
                required(object, "y").getAsDouble(),
                required(object, "z").getAsDouble(),
                required(object, "diedAtEpochMillis").getAsLong()
        );
    }

    private WaypointGroup decodeGroup(JsonObject object) {
        return new WaypointGroup(
                required(object, "id").getAsString(),
                required(object, "displayName").getAsString()
        );
    }

    private JsonObject encodeWaypoint(Waypoint waypoint) {
        JsonObject object = new JsonObject();
        object.addProperty("id", waypoint.id().toString());
        object.addProperty("name", waypoint.name());
        object.addProperty("colorRgb", waypoint.colorRgb());
        object.addProperty("iconId", waypoint.iconId());
        object.addProperty("group", waypoint.group());
        object.addProperty("dimensionId", waypoint.dimensionId());
        object.addProperty("x", waypoint.x());
        object.addProperty("y", waypoint.y());
        object.addProperty("z", waypoint.z());
        object.addProperty("visible", waypoint.visible());
        object.addProperty("favorite", waypoint.favorite());
        object.addProperty("createdAtEpochMillis", waypoint.createdAtEpochMillis());
        return object;
    }

    private JsonObject encodeDeath(DeathPoint death) {
        JsonObject object = new JsonObject();
        object.addProperty("dimensionId", death.dimensionId());
        object.addProperty("x", death.x());
        object.addProperty("y", death.y());
        object.addProperty("z", death.z());
        object.addProperty("diedAtEpochMillis", death.diedAtEpochMillis());
        return object;
    }

    private JsonObject encodeGroup(WaypointGroup group) {
        JsonObject object = new JsonObject();
        object.addProperty("id", group.id());
        object.addProperty("displayName", group.displayName());
        return object;
    }

    private static JsonElement required(JsonObject object, String field) {
        JsonElement value = object.get(field);
        if (value == null || value.isJsonNull()) {
            throw new JsonParseException("Missing required field: " + field);
        }
        return value;
    }

    private static boolean optionalBoolean(JsonObject object, String field, boolean fallback) {
        JsonElement value = object.get(field);
        if (value == null || value.isJsonNull()) {
            return fallback;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new JsonParseException("Field must be a boolean: " + field);
        }
        return value.getAsBoolean();
    }
}
