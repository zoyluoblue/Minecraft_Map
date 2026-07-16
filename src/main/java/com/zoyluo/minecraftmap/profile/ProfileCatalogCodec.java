package com.zoyluo.minecraftmap.profile;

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
import java.util.List;
import java.util.Objects;

public final class ProfileCatalogCodec {
    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder()
            .disableHtmlEscaping()
            .setPrettyPrinting()
            .create();

    public ProfileCatalog decode(String json) throws IOException {
        return decodeDocument(json.getBytes(StandardCharsets.UTF_8)).catalog();
    }

    public String encode(ProfileCatalog catalog) {
        return new String(encodeDocument(catalog, new JsonObject()), StandardCharsets.UTF_8);
    }

    DecodedCatalog decodeDocument(byte[] bytes) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IOException("Profile catalog root must be an object");
            }
            JsonObject root = parsed.getAsJsonObject();
            int schema = required(root, "schemaVersion").getAsInt();
            if (schema != SCHEMA_VERSION) {
                throw new UnsupportedDataVersionException("profile catalog", schema, SCHEMA_VERSION);
            }
            JsonArray array = required(root, "profiles").getAsJsonArray();
            if (array.isEmpty() || array.size() > ProfileCatalog.MAX_PROFILES) {
                throw new IOException("Profile catalog size is outside the supported range");
            }
            List<ProfileCatalogEntry> profiles = new ArrayList<>(array.size());
            for (JsonElement element : array) {
                JsonObject profile = element.getAsJsonObject();
                profiles.add(new ProfileCatalogEntry(
                        required(profile, "manualProfileId").getAsString(),
                        text(profile, "displayName", ""),
                        required(profile, "createdAtEpochMillis").getAsLong(),
                        required(profile, "updatedAtEpochMillis").getAsLong(),
                        bool(profile, "archived", false)
                ));
            }
            ProfileCatalog catalog = new ProfileCatalog(
                    profiles,
                    required(root, "lastSelectedManualProfileId").getAsString()
            );
            JsonObject extensions = root.deepCopy();
            extensions.remove("schemaVersion");
            extensions.remove("profiles");
            extensions.remove("lastSelectedManualProfileId");
            return new DecodedCatalog(catalog, extensions);
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException exception) {
            throw new IOException("Profile catalog JSON is invalid", exception);
        }
    }

    byte[] encodeDocument(ProfileCatalog catalog, JsonObject extensionFields) {
        Objects.requireNonNull(catalog, "catalog");
        JsonObject root = extensionFields == null ? new JsonObject() : extensionFields.deepCopy();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        root.addProperty("lastSelectedManualProfileId", catalog.lastSelectedManualProfileId());
        JsonArray profiles = new JsonArray();
        for (ProfileCatalogEntry profile : catalog.profiles()) {
            JsonObject object = new JsonObject();
            object.addProperty("manualProfileId", profile.manualProfileId());
            object.addProperty("displayName", profile.displayName());
            object.addProperty("createdAtEpochMillis", profile.createdAtEpochMillis());
            object.addProperty("updatedAtEpochMillis", profile.updatedAtEpochMillis());
            object.addProperty("archived", profile.archived());
            profiles.add(object);
        }
        root.add("profiles", profiles);
        return GSON.toJson(root).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonElement required(JsonObject object, String field) {
        JsonElement value = object.get(field);
        if (value == null || value.isJsonNull()) {
            throw new JsonParseException("Missing required field: " + field);
        }
        return value;
    }

    private static String text(JsonObject object, String field, String fallback) {
        JsonElement value = object.get(field);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsString();
    }

    private static boolean bool(JsonObject object, String field, boolean fallback) {
        JsonElement value = object.get(field);
        return value == null || value.isJsonNull() || !value.isJsonPrimitive()
                ? fallback
                : value.getAsBoolean();
    }

    record DecodedCatalog(ProfileCatalog catalog, JsonObject extensionFields) {
        DecodedCatalog {
            Objects.requireNonNull(catalog, "catalog");
            extensionFields = extensionFields == null ? new JsonObject() : extensionFields.deepCopy();
        }

        @Override
        public JsonObject extensionFields() {
            return extensionFields.deepCopy();
        }
    }
}
