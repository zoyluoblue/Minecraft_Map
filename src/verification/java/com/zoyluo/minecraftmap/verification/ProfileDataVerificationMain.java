package com.zoyluo.minecraftmap.verification;

import com.zoyluo.minecraftmap.client.screen.SettingsScreenLayoutVerification;
import com.zoyluo.minecraftmap.client.screen.SettingSliderWidgetVerification;
import com.zoyluo.minecraftmap.client.screen.ProfileManagerScreenLayoutVerification;
import com.zoyluo.minecraftmap.client.screen.RadarFilterScreenLayoutVerification;
import com.zoyluo.minecraftmap.client.render.HudCoordinateLayoutVerification;
import com.zoyluo.minecraftmap.config.MapConfig;
import com.zoyluo.minecraftmap.config.MapConfigCodec;
import com.zoyluo.minecraftmap.config.MapConfigStore;
import com.zoyluo.minecraftmap.config.ConfigScopes;
import com.zoyluo.minecraftmap.config.MinimapShortcutAction;
import com.zoyluo.minecraftmap.config.PerformancePreset;
import com.zoyluo.minecraftmap.config.ScopedConfigTransactionStore;
import com.zoyluo.minecraftmap.input.ShortcutAction;
import com.zoyluo.minecraftmap.input.ShortcutBinding;
import com.zoyluo.minecraftmap.input.ShortcutBindings;
import com.zoyluo.minecraftmap.profile.InstallationSalt;
import com.zoyluo.minecraftmap.profile.InstallationSaltStore;
import com.zoyluo.minecraftmap.profile.InstallationSaltStoreVerification;
import com.zoyluo.minecraftmap.profile.PlayerScopeIdentity;
import com.zoyluo.minecraftmap.profile.ProfileCatalog;
import com.zoyluo.minecraftmap.profile.ProfileCatalogEntry;
import com.zoyluo.minecraftmap.profile.ProfileCatalogService;
import com.zoyluo.minecraftmap.profile.ProfileCatalogStore;
import com.zoyluo.minecraftmap.profile.ProfileIdentity;
import com.zoyluo.minecraftmap.profile.ProfilePaths;
import com.zoyluo.minecraftmap.profile.RecoveringJsonFile;
import com.zoyluo.minecraftmap.profile.SafePathSegment;
import com.zoyluo.minecraftmap.persistence.UnsupportedDataVersionException;
import com.zoyluo.minecraftmap.session.ProfileWriterVerification;
import com.zoyluo.minecraftmap.waypoint.CoordinateParser;
import com.zoyluo.minecraftmap.waypoint.DeathPoint;
import com.zoyluo.minecraftmap.waypoint.DuplicateWaypointFinder;
import com.zoyluo.minecraftmap.waypoint.Waypoint;
import com.zoyluo.minecraftmap.waypoint.WaypointData;
import com.zoyluo.minecraftmap.waypoint.WaypointDataCodec;
import com.zoyluo.minecraftmap.waypoint.WaypointGroup;
import com.zoyluo.minecraftmap.waypoint.WaypointService;
import com.zoyluo.minecraftmap.waypoint.WaypointStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class ProfileDataVerificationMain {
    private static int checks;

    private ProfileDataVerificationMain() {
    }

    public static void main(String[] arguments) throws Exception {
        Path temporaryRoot = Files.createTempDirectory("minecraft-map-profile-verification-");
        try {
            verifyInstallationSalt(temporaryRoot.resolve("installation"));
            verifyBoundedJsonIo(temporaryRoot.resolve("bounded-json"));
            ProfileIdentity identity = verifyIdentityAndPaths(temporaryRoot.resolve("data"));
            ProfilePaths profilePaths = new ProfilePaths(temporaryRoot.resolve("data"));
            verifyProfileCatalog(temporaryRoot.resolve("data"), identity);
            Path profileDirectory = profilePaths.profileDirectory(identity);
            verifyConfig(profileDirectory);
            checks += SettingsScreenLayoutVerification.verify();
            checks += SettingSliderWidgetVerification.verify();
            checks += RadarFilterScreenLayoutVerification.verify();
            checks += ProfileManagerScreenLayoutVerification.verify();
            checks += HudCoordinateLayoutVerification.verify();
            verifyWaypoints(profileDirectory);
            checks += ProfileWriterVerification.verify(temporaryRoot.resolve("profile-writer"));
            verifyNoServerAddressLeak(temporaryRoot, "Play.Example.COM:25565");
            System.out.println("Profile/data verification passed: " + checks + " checks");
        } finally {
            deleteRecursively(temporaryRoot);
        }
    }

    private static void verifyInstallationSalt(Path installationRoot) throws IOException {
        InstallationSaltStore store = new InstallationSaltStore(installationRoot);
        InstallationSalt first = store.loadOrCreate();
        InstallationSalt second = new InstallationSaltStore(installationRoot).loadOrCreate();
        check(first.equals(second), "Installation salt must remain stable across store instances");
        check(first.copyBytes().length == InstallationSalt.BYTE_LENGTH, "Installation salt must contain 256 bits");

        byte[] mutableCopy = first.copyBytes();
        mutableCopy[0] ^= 0x7F;
        check(!java.util.Arrays.equals(mutableCopy, first.copyBytes()), "Installation salt must return defensive copies");

        Path saltFile = installationRoot.resolve("installation-salt.json");
        Path backup = saltFile.resolveSibling("installation-salt.json.bak");
        check(Files.isRegularFile(backup), "Installation salt creation must establish a verified backup");
        Files.writeString(saltFile, "{broken-salt", StandardCharsets.UTF_8);
        InstallationSalt recovered = new InstallationSaltStore(installationRoot).loadOrCreate();
        check(recovered.equals(first), "Installation salt must recover from its verified backup");

        Path contendedRoot = installationRoot.resolve("contended");
        IOException lockFailure = InstallationSaltStoreVerification.heldLockFailure(contendedRoot);
        check("MMAP-INSTALLATION-SALT-LOCK-TIMEOUT".equals(lockFailure.getMessage()),
                "A same-JVM held salt lock must fail with the stable bounded-timeout error");
        check(!Files.exists(contendedRoot.resolve("installation-salt.json")),
                "Lock timeout must not create or mutate installation salt data");
    }

    private static void verifyBoundedJsonIo(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path target = directory.resolve("bounded.json");
        byte[] valid = "{\"schemaVersion\":1}".getBytes(StandardCharsets.UTF_8);
        RecoveringJsonFile.Decoder<String> decoder = bytes -> {
            if (!java.util.Arrays.equals(valid, bytes)) {
                throw new IOException("Unexpected bounded JSON fixture");
            }
            return "valid";
        };
        RecoveringJsonFile.save(target, valid, 64, decoder);
        Path backup = target.resolveSibling(target.getFileName() + ".bak");

        Files.write(target, new byte[65]);
        RecoveringJsonFile.LoadResult<String> recovered = RecoveringJsonFile
                .load(target, 64, decoder)
                .orElseThrow();
        check(recovered.recoveredFromBackup() && recovered.value().equals("valid"),
                "Oversized JSON primary must be rejected before allocation and recover from its bounded backup");

        Files.write(backup, new byte[65]);
        RecoveringJsonFile.save(target, valid, 64, decoder);
        check(Files.size(target) <= 64 && Files.size(backup) <= 64,
                "Atomic validation must replace an oversized backup only from a bounded valid primary");
    }

    private static ProfileIdentity verifyIdentityAndPaths(Path dataRoot) {
        byte[] saltBytes = new byte[InstallationSalt.BYTE_LENGTH];
        for (int index = 0; index < saltBytes.length; index++) {
            saltBytes[index] = (byte) (index * 7 + 3);
        }
        InstallationSalt salt = new InstallationSalt(saltBytes);
        UUID player = UUID.fromString("d8649c20-c801-46a6-9c57-102f68ec6a39");
        String manualProfile = "map-11111111-2222-3333-4444-555555555555";
        String rawServer = "Play.Example.COM:25565";

        ProfileIdentity identity = ProfileIdentity.derive(salt, rawServer, player, manualProfile);
        ProfileIdentity normalized = ProfileIdentity.derive(
                salt,
                "  play.example.com:25565  ",
                player,
                manualProfile
        );
        check(identity.equals(normalized), "Server identity normalization must be deterministic");
        check(!identity.equals(ProfileIdentity.derive(
                salt,
                "other.example.com:25565",
                player,
                manualProfile
        )), "Different servers must be isolated");
        check(!identity.playerId().equals(ProfileIdentity.derive(
                salt,
                rawServer,
                UUID.fromString("70114f09-03c1-4b87-9873-27e12d66dff7"),
                manualProfile
        ).playerId()), "Different players must be isolated");
        check(!identity.profileId().equals(ProfileIdentity.derive(
                salt,
                rawServer,
                player,
                "map-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        ).profileId()), "Different manual profiles must be isolated");

        ProfilePaths paths = new ProfilePaths(dataRoot);
        Path profile = paths.profileDirectory(identity);
        Path dimension = paths.dimensionDirectory(identity, "minecraft:the_nether");
        String profileText = profile.toString().toLowerCase(java.util.Locale.ROOT);
        check(profile.startsWith(dataRoot.toAbsolutePath().normalize()), "Profile path must stay under the data root");
        check(profileText.contains(identity.serverId()), "Profile path must contain the HMAC server segment");
        check(profileText.contains(identity.playerId()), "Profile path must contain the HMAC player segment");
        check(profileText.contains(identity.profileId()), "Profile path must contain the HMAC profile segment");
        check(!profileText.contains("play.example.com"), "Profile path must not leak the server address");
        check(!profileText.contains(player.toString()), "Profile path must not leak the player UUID");
        check(!profileText.contains(manualProfile), "Profile path must not leak the manual profile ID");
        check(!dimension.toString().contains("minecraft:the_nether"), "Dimension path must use a safe encoded ID");

        expectThrows(
                IllegalArgumentException.class,
                () -> ProfileIdentity.derive(salt, rawServer, player, "../escape"),
                "Manual profile traversal must be rejected"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> SafePathSegment.require("../../escape", "segment"),
                "Unsafe path segments must be rejected"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> paths.dimensionDirectory(identity, "minecraft:../escape"),
                "Dimension traversal must be rejected"
        );
        return identity;
    }

    private static void verifyProfileCatalog(Path dataRoot, ProfileIdentity seedIdentity) throws Exception {
        ProfilePaths paths = new ProfilePaths(dataRoot);
        PlayerScopeIdentity playerScope = new PlayerScopeIdentity(seedIdentity.serverId(), seedIdentity.playerId());
        Path playerDirectory = paths.playerDirectory(playerScope);
        ProfileCatalogStore store = new ProfileCatalogStore(playerDirectory);
        ProfileCatalogStore.LoadResult initialLoad = store.loadOrCreate();
        ProfileCatalog initial = initialLoad.catalog();
        check(initial.profiles().size() == 1, "A new player scope must receive one default map profile");
        check(initial.profiles().getFirst().displayName().isEmpty(),
                "The automatic default profile must not persist a localized display name");
        check(initial.lastSelectedManualProfileId().equals(initial.profiles().getFirst().manualProfileId()),
                "The default map profile must be selected");

        ProfileCatalogService service = new ProfileCatalogService(initial);
        var seasonTwo = service.create("Season Two", 10_000);
        check(service.selectedProfile().equals(seasonTwo), "Creating a profile must select it");
        var renamed = service.rename(seasonTwo.manualProfileId(), "Long-Term World", 11_000);
        check(renamed.displayName().equals("Long-Term World"), "Profile rename must update user display text");
        service.switchTo(initial.profiles().getFirst().manualProfileId());
        check(service.selectedProfile().manualProfileId().equals(initial.lastSelectedManualProfileId()),
                "Profile switching must update the stable selected ID");
        ProfileCatalog beforeFailedCreate = service.snapshot();
        ProfileCatalogEntry transientProfile = service.create("Transient", 10_500);
        service.restore(beforeFailedCreate);
        check(service.snapshot().equals(beforeFailedCreate)
                        && service.snapshot().profiles().stream().noneMatch(
                        profile -> profile.manualProfileId().equals(transientProfile.manualProfileId())
                ),
                "Catalog transaction rollback must remove a failed create without phantom entries");

        byte[] fixedSaltBytes = new byte[InstallationSalt.BYTE_LENGTH];
        for (int index = 0; index < fixedSaltBytes.length; index++) {
            fixedSaltBytes[index] = (byte) (index * 7 + 3);
        }
        ProfileIdentity seasonIdentity = ProfileIdentity.forManualProfile(
                new InstallationSalt(fixedSaltBytes),
                playerScope,
                seasonTwo.manualProfileId()
        );
        Path archivedProfileDirectory = paths.profileDirectory(seasonIdentity);
        Files.createDirectories(archivedProfileDirectory);
        Path marker = archivedProfileDirectory.resolve("map-history.marker");
        Files.writeString(marker, "must-survive-archive", StandardCharsets.UTF_8);
        service.archive(seasonTwo.manualProfileId(), 12_000);
        check(Files.isRegularFile(marker), "Archiving a profile must not delete its map directory");
        check(service.activeProfiles().size() == 1, "Archived profiles must leave the active list");

        ProfileCatalog saved = service.snapshot();
        store.save(saved);
        ProfileCatalog rejoined = new ProfileCatalogStore(playerDirectory).loadOrCreate().catalog();
        check(rejoined.equals(saved), "Profile catalog selection and archive state must survive reconnect");

        String catalogJson = Files.readString(store.file(), StandardCharsets.UTF_8);
        Files.writeString(
                store.file(),
                catalogJson.replaceFirst("\\{", "{\n  \"futureCatalogField\": \"preserve-me\","),
                StandardCharsets.UTF_8
        );
        ProfileCatalogStore futureStore = new ProfileCatalogStore(playerDirectory);
        ProfileCatalog futureCatalog = futureStore.loadOrCreate().catalog();
        futureStore.save(futureCatalog);
        check(Files.readString(futureStore.file(), StandardCharsets.UTF_8).contains("futureCatalogField"),
                "Unknown profile catalog fields must survive load/save");
        Files.writeString(futureStore.file(), "{broken-catalog", StandardCharsets.UTF_8);
        ProfileCatalogStore.LoadResult recoveredCatalog = new ProfileCatalogStore(playerDirectory).loadOrCreate();
        check(recoveredCatalog.recoveredFromBackup() && !recoveredCatalog.repairPending(),
                "Profile catalog must recover from its latest valid backup");
        check(recoveredCatalog.catalog().equals(futureCatalog),
                "Recovered profile catalog must preserve selection and archive state");

        byte[] saltBytes = new byte[InstallationSalt.BYTE_LENGTH];
        java.util.Arrays.fill(saltBytes, (byte) 9);
        InstallationSalt isolationSalt = new InstallationSalt(saltBytes);
        PlayerScopeIdentity firstPlayer = ProfileIdentity.derivePlayerScope(
                isolationSalt,
                "same.example.net:25565",
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        );
        PlayerScopeIdentity secondPlayer = ProfileIdentity.derivePlayerScope(
                isolationSalt,
                "same.example.net:25565",
                UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        );
        check(!paths.catalogFile(firstPlayer).equals(paths.catalogFile(secondPlayer)),
                "The same server must isolate profile catalogs by player HMAC");
        check(!paths.catalogFile(firstPlayer).toString().contains("aaaaaaaa-aaaa"),
                "Catalog paths must not expose raw player UUIDs");

        expectThrows(
                IllegalArgumentException.class,
                () -> service.rename(
                        initial.lastSelectedManualProfileId(),
                        "x".repeat(65),
                        13_000
                ),
                "Profile display names must be bounded"
        );
        expectThrows(
                IllegalStateException.class,
                () -> new ProfileCatalogService(ProfileCatalog.initial("map-only", 1)).archive("map-only", 2),
                "The final active profile must not be archived"
        );
    }

    private static void verifyConfig(Path profileDirectory) throws Exception {
        MapConfig defaults = MapConfig.defaults();
        check(defaults.performancePreset() == PerformancePreset.BALANCED, "Balanced must be the default preset");
        check(defaults.radarRangeBlocks() == 64, "Radar must default to 64 blocks");
        check(defaults.diskCacheBytes() == 512L * MapConfig.MIB, "Disk cache must default to 512 MiB");
        check(defaults.activeCacheBytes() == 128L * MapConfig.MIB, "Active cache must default to 128 MiB");
        check(!defaults.fairPlayMode(), "New profiles must default to full radar mode");
        check(defaults.minimap().enabled()
                        && defaults.minimap().shape() == MapConfig.MinimapShape.CIRCLE
                        && defaults.minimap().corner() == MapConfig.MinimapCorner.TOP_LEFT
                        && defaults.minimap().showCardinals(),
                "Minimap defaults must be enabled, circular, top-left, and cardinal-visible");
        check(defaults.minimap().size() == 128
                        && defaults.minimap().margin() == 8
                        && defaults.minimap().orientation() == MapConfig.MinimapOrientation.NORTH_FIXED,
                "Minimap defaults must match the approved size, margin, and orientation");
        check(defaults.renderingMode() == MapConfig.RenderingMode.DETAILED,
                "Detailed rendering must be the default");
        check(defaults.worldMap().sliceFollowsPlayer() && defaults.worldMap().dimensionViews().isEmpty(),
                "World map must default to following the current slice with no stale views");
        check(defaults.controls().equals(ShortcutBindings.defaults()),
                "Missing shortcut configuration must retain the complete approved defaults");
        check(defaults.radar().excludedEntityTypeIds().isEmpty(),
                "New profiles must enable every living entity type by default");
        check(defaults.waypoints().defaultGroup().equals("general")
                        && defaults.waypoints().defaultColorRgb() == 0x35CFF2
                        && defaults.waypoints().defaultIconId().equals("minecraft_map:marker")
                        && defaults.waypoints().teleportConfirmation(),
                "Coordinate defaults must start in General with cyan Marker and confirmation enabled");
        expectThrows(
                IllegalArgumentException.class,
                () -> new MapConfig.WaypointSettings(true, true, "", 0x35CFF2,
                        "minecraft_map:marker", true),
                "Blank default waypoint groups must be rejected before Settings choice construction"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> new MapConfig.WaypointSettings(true, true, "future-group", 0x35CFF2,
                        "minecraft_map:marker", true),
                "Unknown default waypoint groups must not enter persisted global settings"
        );

        ShortcutBindings globalControls = defaults.controls().withBinding(
                ShortcutAction.OPEN_WORLD_MAP,
                ShortcutBinding.key("key.keyboard.g")
        );
        ShortcutBindings profileControls = defaults.controls().withBinding(
                ShortcutAction.OPEN_WORLD_MAP,
                ShortcutBinding.key("key.keyboard.h")
        );
        Set<String> profileRadarExclusions = Set.of(
                "examplemod:crystal_beast",
                "minecraft:zombie"
        );

        MapConfig.WaypointSettings globalWaypointDefaults = new MapConfig.WaypointSettings(
                true, true, "danger", 0xEB5757, "minecraft_map:home", false
        );
        MapConfig global = new MapConfig(
                defaults.minimap(), defaults.worldMap(), defaults.radar(), globalWaypointDefaults,
                MapConfig.RenderingMode.FAST,
                new MapConfig.PerformanceSettings(
                        PerformancePreset.HIGH_RESPONSE,
                        1024L * MapConfig.MIB,
                        256L * MapConfig.MIB
                ),
                false, true, true, false,
                globalControls
        );
        MapConfig profile = new MapConfig(
                defaults.minimap(),
                new MapConfig.WorldMapSettings(2.0, true, false, -2, java.util.Map.of()),
                new MapConfig.RadarSettings(false, 32, profileRadarExclusions),
                new MapConfig.WaypointSettings(false, false),
                MapConfig.RenderingMode.DETAILED,
                defaults.performance(),
                true, false, false, true,
                profileControls
        );
        MapConfig server = MapConfig.defaults().withFairPlayMode(true).withServerRulesWarningShown(true);
        MapConfig scoped = ConfigScopes.merge(global, server, profile);
        check(scoped.renderingMode() == MapConfig.RenderingMode.FAST
                        && scoped.performancePreset() == PerformancePreset.HIGH_RESPONSE
                        && scoped.privacyMode() && scoped.reducedMotion(),
                "Global presentation and performance settings must override profile copies");
        check(scoped.worldMap().caveModeManuallyEnabled()
                        && !scoped.entityRadarEnabled()
                        && scoped.radarRangeBlocks() == 32
                        && scoped.fairPlayMode()
                        && scoped.serverRulesWarningShown(),
                "Profile gameplay and per-server warning settings must remain isolated");
        check(scoped.controls().equals(globalControls)
                        && ConfigScopes.globalProjection(scoped).controls().equals(globalControls)
                        && ConfigScopes.profileProjection(scoped).controls().equals(ShortcutBindings.defaults()),
                "Shortcut bindings must be owned only by the global scope");
        check(scoped.radar().excludedEntityTypeIds().equals(profileRadarExclusions)
                        && ConfigScopes.profileProjection(scoped).radar().excludedEntityTypeIds()
                        .equals(profileRadarExclusions)
                        && ConfigScopes.serverProjection(scoped).radar().excludedEntityTypeIds().isEmpty(),
                "Radar exclusions must be owned only by the profile scope");
        check(!scoped.waypoints().beaconEnabled()
                        && !scoped.waypoints().edgeIndicatorEnabled()
                        && scoped.waypoints().defaultGroup().equals("danger")
                        && scoped.waypoints().defaultColorRgb() == 0xEB5757
                        && scoped.waypoints().defaultIconId().equals("minecraft_map:home")
                        && !scoped.waypoints().teleportConfirmation(),
                "Waypoint rendering must stay profile-owned while coordinate defaults stay global");
        check(ConfigScopes.globalProjection(scoped).waypoints().defaultGroup().equals("danger")
                        && ConfigScopes.profileProjection(scoped).waypoints().defaultGroup().equals("general")
                        && !ConfigScopes.profileProjection(scoped).waypoints().beaconEnabled(),
                "Coordinate preferences and waypoint rendering must project to separate scopes");
        check(ConfigScopes.merge(
                        ConfigScopes.globalProjection(scoped),
                        ConfigScopes.serverProjection(scoped),
                        ConfigScopes.profileProjection(scoped)
                ).equals(scoped),
                "Three ownership projections must reconstruct the merged config exactly");

        MapConfigCodec codec = new MapConfigCodec();
        MapConfig low = codec.decode("""
                {
                  "schemaVersion": 1,
                  "performancePreset": "unknown_future_preset",
                  "radarRangeBlocks": -400,
                  "diskCacheBytes": 1,
                  "activeCacheBytes": 999999999999,
                  "fairPlayMode": true,
                  "futureSetting": {"enabled": true}
                }
                """);
        check(low.performancePreset() == PerformancePreset.BALANCED, "Unknown presets must fall back to Balanced");
        check(low.radarRangeBlocks() == 16, "Radar range must clamp to the minimum");
        check(low.diskCacheBytes() == MapConfig.MIN_DISK_CACHE_BYTES, "Disk cache must clamp to its minimum");
        check(low.activeCacheBytes() == low.diskCacheBytes(), "Active cache must not exceed the disk budget");
        check(low.fairPlayMode(), "Fair Play setting must round-trip as a language-neutral boolean");
        check(low.controls().equals(ShortcutBindings.defaults())
                        && low.radar().excludedEntityTypeIds().isEmpty()
                        && low.waypoints().equals(MapConfig.WaypointSettings.defaults()),
                "Schema-1 configs without controls, radar exclusions, or coordinate defaults must remain backward compatible");
        check(new MapConfig(
                PerformancePreset.HIGH_RESPONSE,
                999,
                MapConfig.MAX_DISK_CACHE_BYTES + 1,
                MapConfig.MAX_ACTIVE_CACHE_BYTES + 1,
                false,
                true,
                true
        ).radarRangeBlocks() == 128, "Radar range must clamp to the hard maximum");

        MapConfig complete = new MapConfig(
                new MapConfig.MinimapSettings(
                        false,
                        MapConfig.MinimapShape.CIRCLE,
                        MapConfig.MinimapCorner.TOP_CENTER,
                        220,
                        24,
                        3.5,
                        MapConfig.MinimapOrientation.PLAYER_ROTATED,
                        false,
                        0.7,
                        false,
                        false,
                        true,
                        true,
                        true,
                        false,
                        1.5
                ),
                new MapConfig.WorldMapSettings(
                        2.0,
                        true,
                        false,
                        -3,
                        java.util.Map.of(
                                "minecraft:overworld",
                                new MapConfig.DimensionView(
                                        400.5,
                                        -120.25,
                                        4.0,
                                        -3,
                                        MapConfig.DimensionLayerMode.LOCKED_SLICE
                                ),
                                "minecraft:the_nether",
                                new MapConfig.DimensionView(
                                        -40.0,
                                        80.0,
                                        2.0,
                                        5,
                                        MapConfig.DimensionLayerMode.FOLLOW_PLAYER
                                )
                        )
                ),
                new MapConfig.RadarSettings(false, 72, profileRadarExclusions),
                new MapConfig.WaypointSettings(
                        false, false, "resources", 0x9B6DFF,
                        "minecraft_map:portal", false
                ),
                MapConfig.RenderingMode.FAST,
                new MapConfig.PerformanceSettings(
                        PerformancePreset.HIGH_RESPONSE,
                        1024L * MapConfig.MIB,
                        256L * MapConfig.MIB
                ),
                true,
                true,
                true,
                true,
                globalControls
        );
        String completeJson = codec.encode(complete);
        check(codec.decode(completeJson).equals(complete),
                "The complete 1.0 config surface must round-trip without localized values");
        check(completeJson.indexOf("examplemod:crystal_beast")
                        < completeJson.indexOf("minecraft:zombie"),
                "Radar exclusion IDs must encode in deterministic lexical order");

        MapConfig partiallyMalformedControls = codec.decode("""
                {
                  "schemaVersion": 1,
                  "controls": {
                    "open_world_map": {"primaryKey": "key.keyboard.g", "modifiers": []},
                    "open_settings": {"primaryKey": "key.keyboard.left.alt", "modifiers": []}
                  }
                }
                """);
        check(partiallyMalformedControls.controls().binding(ShortcutAction.OPEN_WORLD_MAP)
                        .equals(ShortcutBinding.key("key.keyboard.g"))
                        && partiallyMalformedControls.controls().binding(ShortcutAction.OPEN_SETTINGS)
                        .equals(ShortcutBindings.defaults().binding(ShortcutAction.OPEN_SETTINGS))
                        && partiallyMalformedControls.controls().binding(ShortcutAction.OPEN_COORDINATE_MANAGER)
                        .equals(ShortcutBinding.key(ShortcutBindings.KEY_B)),
                "Malformed or missing optional shortcuts must fall back without discarding valid bindings");

        MapConfig duplicateControls = codec.decode("""
                {
                  "schemaVersion": 1,
                  "controls": {
                    "open_world_map": {"primaryKey": "key.keyboard.g", "modifiers": []},
                    "open_settings": {"primaryKey": "key.keyboard.g", "modifiers": []}
                  }
                }
                """);
        check(duplicateControls.controls().equals(ShortcutBindings.defaults()),
                "A hand-edited exact shortcut conflict must recover to the complete safe defaults");
        MapConfig sanitizedRadarExclusions = codec.decode("""
                {
                  "schemaVersion": 1,
                  "radar": {
                    "excludedEntityTypeIds": [
                      "missing_namespace",
                      "minecraft:cow",
                      42
                    ]
                  }
                }
                """);
        check(sanitizedRadarExclusions.radar().excludedEntityTypeIds().equals(Set.of("minecraft:cow")),
                "Malformed optional radar IDs must be skipped while valid selections survive");

        MapConfig bottomCentered = codec.decode("""
                {
                  "schemaVersion": 1,
                  "minimap": {"corner": "bottom_center"}
                }
                """);
        check(bottomCentered.minimap().corner() == MapConfig.MinimapCorner.BOTTOM_CENTER,
                "The centered minimap positions must decode without a config schema migration");
        MapConfig.MinimapSettings minimumMinimap = defaults.minimap()
                .withSize(MapConfig.MIN_MINIMAP_SIZE)
                .withZoom(MapConfig.MIN_MINIMAP_ZOOM);
        check(MinimapShortcutAction.ZOOM_OUT.apply(minimumMinimap).equals(minimumMinimap)
                        && MinimapShortcutAction.FRAME_SHRINK.apply(minimumMinimap).equals(minimumMinimap),
                "Minimap shortcut decreases must respect hard lower bounds");
        MapConfig.MinimapSettings maximumMinimap = defaults.minimap()
                .withSize(MapConfig.MAX_MINIMAP_SIZE)
                .withZoom(MapConfig.MAX_MINIMAP_ZOOM);
        check(MinimapShortcutAction.ZOOM_IN.apply(maximumMinimap).equals(maximumMinimap)
                        && MinimapShortcutAction.FRAME_GROW.apply(maximumMinimap).equals(maximumMinimap),
                "Minimap shortcut increases must respect hard upper bounds");
        MapConfig.MinimapSettings adjustedMinimap = MinimapShortcutAction.FRAME_GROW.apply(
                MinimapShortcutAction.ZOOM_IN.apply(defaults.minimap())
        );
        check(adjustedMinimap.zoom() == defaults.minimap().zoom() + MapConfig.MINIMAP_ZOOM_STEP
                        && adjustedMinimap.size() == defaults.minimap().size() + MapConfig.MINIMAP_SIZE_STEP,
                "Minimap shortcuts must use the approved zoom and frame-size steps");

        MapConfig legacyDimensionModes = codec.decode("""
                {
                  "schemaVersion": 1,
                  "worldMap": {
                    "caveModeManuallyEnabled": true,
                    "sliceFollowsPlayer": false,
                    "lockedSliceLayer": -4,
                    "dimensionViews": {
                      "minecraft:overworld": {"lockedSliceLayer": -3},
                      "minecraft:the_nether": {"lockedSliceLayer": 2},
                      "minecraft:the_end": {"lockedSliceLayer": 4}
                    }
                  }
                }
                """);
        check(legacyDimensionModes.worldMap().dimensionViews().get("minecraft:overworld").layerMode()
                        == MapConfig.DimensionLayerMode.LOCKED_SLICE
                        && legacyDimensionModes.worldMap().dimensionViews().get("minecraft:the_nether").layerMode()
                        == MapConfig.DimensionLayerMode.LOCKED_SLICE
                        && legacyDimensionModes.worldMap().dimensionViews().get("minecraft:the_end").layerMode()
                        == MapConfig.DimensionLayerMode.SURFACE,
                "Schema-1 dimension views without layerMode must derive the legacy per-dimension behavior");
        check(codec.encode(legacyDimensionModes).contains("\"layerMode\""),
                "A legacy config rewrite must persist explicit per-dimension layer modes without a schema bump");

        MapConfig clampedNested = codec.decode("""
                {
                  "schemaVersion": 1,
                  "minimap": {
                    "size": 9999,
                    "margin": -9,
                    "zoom": 100,
                    "opacity": -1,
                    "guiScale": 99
                  },
                  "worldMap": {
                    "defaultZoom": 0,
                    "lockedSliceLayer": 999,
                    "dimensionViews": {
                      "minecraft:overworld": {
                        "centerX": 999999999,
                        "centerZ": -999999999,
                        "zoom": 99,
                        "lockedSliceLayer": -999
                      }
                    }
                  },
                  "radar": {"rangeBlocks": 999}
                }
                """);
        check(clampedNested.minimap().size() == 256 && clampedNested.minimap().margin() == 0,
                "Minimap size and margin must clamp to approved bounds");
        check(clampedNested.minimap().zoom() == 16.0
                        && clampedNested.minimap().opacity() == 0.0
                        && clampedNested.minimap().guiScale() == 4.0,
                "Minimap zoom, opacity, and GUI scale must clamp");
        check(clampedNested.worldMap().defaultZoom() == 1.0 / 32.0
                        && clampedNested.worldMap().lockedSliceLayer() == 128,
                "World map zoom and locked slice must clamp");
        MapConfig.DimensionView clampedView = clampedNested.worldMap()
                .dimensionViews()
                .get("minecraft:overworld");
        check(clampedView.centerX() == 30_000_000.0
                        && clampedView.centerZ() == -30_000_000.0
                        && clampedView.zoom() == 8.0
                        && clampedView.lockedSliceLayer() == -128,
                "Per-dimension view values must clamp to safe ranges");
        for (double blocksPerPixel : List.of(0.125D, 4.0D, 8.0D, 16.0D, 32.0D)) {
            double zoom = 1.0D / blocksPerPixel;
            MapConfig.DimensionView view = new MapConfig.DimensionView(
                    1.0D, -1.0D, zoom, 0, MapConfig.DimensionLayerMode.SURFACE
            );
            check(view.zoom() == zoom,
                    "World-map zoom must preserve the full viewport range for " + blocksPerPixel + " BPP");
        }
        check(clampedNested.radarRangeBlocks() == 128, "Nested radar range must clamp to 128");

        Path transactionDirectory = profileDirectory.resolve("transaction-store");
        ScopedConfigTransactionStore transactionStore = new ScopedConfigTransactionStore(transactionDirectory);
        MapConfig transactionConfig = scoped.withRadarRangeBlocks(96);
        transactionStore.savePending(transactionConfig);
        var pendingTransaction = new ScopedConfigTransactionStore(transactionDirectory).load()
                .transaction().orElseThrow();
        check(pendingTransaction.pending() && pendingTransaction.config().equals(transactionConfig),
                "A pending scoped-config transaction must survive restart");
        transactionStore.markCommitted(transactionConfig);
        var committedTransaction = new ScopedConfigTransactionStore(transactionDirectory).load()
                .transaction().orElseThrow();
        check(!committedTransaction.pending() && committedTransaction.config().equals(transactionConfig),
                "A committed scoped-config marker must suppress normal replay");

        Files.createDirectories(profileDirectory);
        Path configFile = profileDirectory.resolve("config.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "performancePreset": "balanced",
                  "radarRangeBlocks": 64,
                  "diskCacheBytes": 536870912,
                  "activeCacheBytes": 134217728,
                  "fairPlayMode": false,
                  "entityRadarEnabled": true,
                  "detailedRendering": true,
                  "minimap": {"futureMinimapField": "keep-nested"},
                  "futureSetting": {"mode": "preserve-me"}
                }
                """, StandardCharsets.UTF_8);
        MapConfigStore unknownPreservingStore = new MapConfigStore(profileDirectory);
        MapConfig loaded = unknownPreservingStore.load().config();
        unknownPreservingStore.save(loaded.withRadarRangeBlocks(96));
        String rewritten = Files.readString(configFile, StandardCharsets.UTF_8);
        check(rewritten.contains("futureSetting"), "Unknown config fields must survive load/save");
        check(rewritten.contains("preserve-me"), "Unknown config values must survive load/save");
        check(rewritten.contains("futureMinimapField") && rewritten.contains("keep-nested"),
                "Unknown nested config fields must survive load/save");

        MapConfigStore store = new MapConfigStore(profileDirectory);
        store.load();
        MapConfig backupVersion = defaults.withRadarRangeBlocks(32);
        store.save(backupVersion);
        MapConfig primaryVersion = defaults.withRadarRangeBlocks(112).withFairPlayMode(true);
        store.save(primaryVersion);
        Files.writeString(store.file(), "{broken-json", StandardCharsets.UTF_8);
        MapConfigStore.LoadResult recovered = new MapConfigStore(profileDirectory).load();
        check(recovered.recoveredFromBackup(), "Corrupt primary config must recover from the latest backup");
        check(!recovered.repairPending(), "Successful config repair must not remain write-blocked");
        check(recovered.config().equals(backupVersion), "Recovered config must match the latest valid backup");
        try (var paths = Files.list(profileDirectory)) {
            check(paths.anyMatch(path -> path.getFileName().toString().contains(".corrupt-")),
                    "Corrupt config must be quarantined");
        }

        Path backupFile = store.file().resolveSibling(store.file().getFileName() + ".bak");
        Files.writeString(store.file(), "{broken-primary", StandardCharsets.UTF_8);
        Files.writeString(backupFile, "{broken-backup", StandardCharsets.UTF_8);
        RecoveringJsonFile.RecoveryRequiredException recoveryRequired;
        try {
            new MapConfigStore(profileDirectory).load();
            throw new AssertionError("Double-corrupt config must require explicit recovery confirmation");
        } catch (RecoveringJsonFile.RecoveryRequiredException expected) {
            checks++;
            recoveryRequired = expected;
        }
        check(Files.readString(store.file(), StandardCharsets.UTF_8).equals("{broken-primary")
                        && Files.readString(backupFile, StandardCharsets.UTF_8).equals("{broken-backup"),
                "Double-corrupt copies must remain untouched before confirmation");
        expectThrows(
                RecoveringJsonFile.RecoveryRequiredException.class,
                () -> new MapConfigStore(profileDirectory).save(defaults),
                "Writes must remain blocked while double-corrupt data awaits confirmation"
        );
        recoveryRequired.recoveryRequest().confirmRebuild();
        check(!Files.exists(store.file()) && !Files.exists(backupFile),
                "Confirmed recovery must remove corrupt copies from active paths");
        try (var paths = Files.list(profileDirectory)) {
            check(paths.filter(path -> path.getFileName().toString().contains(".corrupt-rebuild-")).count() >= 2,
                    "Confirmed recovery must preserve both corrupt copies for diagnosis");
        }
        MapConfigStore rebuiltStore = new MapConfigStore(profileDirectory);
        check(rebuiltStore.load().config().equals(defaults),
                "Confirmed recovery must reopen the affected config with safe defaults");
        rebuiltStore.save(defaults.withRadarRangeBlocks(80));
        check(new MapConfigStore(profileDirectory).load().config().radarRangeBlocks() == 80,
                "Confirmed recovery must restore normal verified writes");
        expectThrows(
                IOException.class,
                recoveryRequired.recoveryRequest()::confirmRebuild,
                "A recovery request must be single-use"
        );

        Path futureDirectory = profileDirectory.resolve("future-schema-fixture");
        MapConfigStore futureWriter = new MapConfigStore(futureDirectory);
        futureWriter.load();
        futureWriter.save(defaults.withRadarRangeBlocks(32));
        futureWriter.save(defaults.withRadarRangeBlocks(48));
        Path futureFile = futureWriter.file();
        Path futureBackup = futureFile.resolveSibling(futureFile.getFileName() + ".bak");
        String futureJson = Files.readString(futureFile, StandardCharsets.UTF_8)
                .replaceFirst("\\\"schemaVersion\\\"\\s*:\\s*1", "\\\"schemaVersion\\\": 99");
        Files.writeString(futureFile, futureJson, StandardCharsets.UTF_8);
        byte[] futurePrimaryBytes = Files.readAllBytes(futureFile);
        byte[] futureBackupBytes = Files.readAllBytes(futureBackup);
        expectThrows(
                UnsupportedDataVersionException.class,
                () -> new MapConfigStore(futureDirectory).load(),
                "A newer config schema must not fall back to an older backup"
        );
        expectThrows(
                UnsupportedDataVersionException.class,
                () -> new MapConfigStore(futureDirectory).save(defaults),
                "A newer config schema must block older writers"
        );
        check(java.util.Arrays.equals(futurePrimaryBytes, Files.readAllBytes(futureFile))
                        && java.util.Arrays.equals(futureBackupBytes, Files.readAllBytes(futureBackup)),
                "Unsupported primary and backup data must remain byte-for-byte unchanged");
        try (var paths = Files.list(futureDirectory)) {
            check(paths.noneMatch(path -> path.getFileName().toString().contains(".corrupt-")),
                    "Unsupported data versions must never be quarantined as corruption");
        }

        Path futureBackupDirectory = profileDirectory.resolve("future-backup-schema-fixture");
        MapConfigStore supportedPrimaryWriter = new MapConfigStore(futureBackupDirectory);
        supportedPrimaryWriter.load();
        supportedPrimaryWriter.save(defaults.withRadarRangeBlocks(32));
        supportedPrimaryWriter.save(defaults.withRadarRangeBlocks(48));
        Path supportedPrimary = supportedPrimaryWriter.file();
        Path futureSchemaBackup = supportedPrimary.resolveSibling(supportedPrimary.getFileName() + ".bak");
        String futureBackupJson = Files.readString(futureSchemaBackup, StandardCharsets.UTF_8)
                .replaceFirst("\\\"schemaVersion\\\"\\s*:\\s*1", "\\\"schemaVersion\\\": 99");
        Files.writeString(futureSchemaBackup, futureBackupJson, StandardCharsets.UTF_8);
        byte[] supportedPrimaryBytes = Files.readAllBytes(supportedPrimary);
        byte[] futureSchemaBackupBytes = Files.readAllBytes(futureSchemaBackup);

        expectThrows(
                UnsupportedDataVersionException.class,
                () -> new MapConfigStore(futureBackupDirectory).save(defaults.withRadarRangeBlocks(64)),
                "A future-schema backup must block an older writer even when primary is valid"
        );
        check(java.util.Arrays.equals(supportedPrimaryBytes, Files.readAllBytes(supportedPrimary)),
                "A valid primary must remain byte-for-byte unchanged when its backup is newer");
        check(java.util.Arrays.equals(futureSchemaBackupBytes, Files.readAllBytes(futureSchemaBackup)),
                "A future-schema backup must never be overwritten by an older writer");
        try (var paths = Files.list(futureBackupDirectory)) {
            check(paths.noneMatch(path -> path.getFileName().toString().contains(".corrupt-")),
                    "A future-schema backup must not be quarantined as corruption");
        }
    }

    private static void verifyWaypoints(Path profileDirectory) throws Exception {
        Waypoint first = waypoint(
                "11111111-1111-1111-1111-111111111111",
                "Base",
                "home",
                "minecraft:overworld",
                10,
                70,
                -20,
                1_000
        );
        Waypoint second = waypoint(
                "22222222-2222-2222-2222-222222222222",
                "Nether Hub",
                "travel",
                "minecraft:the_nether",
                4,
                64,
                9,
                2_000
        );
        Waypoint third = waypoint(
                "33333333-3333-3333-3333-333333333333",
                "Village",
                "travel",
                "minecraft:overworld",
                300,
                80,
                450,
                3_000
        );

        WaypointDataCodec waypointCodec = new WaypointDataCodec();
        WaypointData legacyWaypointData = waypointCodec.decode("""
                {
                  "schemaVersion": 1,
                  "waypoints": [
                    {
                      "id": "44444444-4444-4444-4444-444444444444",
                      "name": "Legacy",
                      "colorRgb": 1122867,
                      "iconId": "minecraft_map:default",
                      "group": "general",
                      "dimensionId": "minecraft:overworld",
                      "x": -12.5,
                      "y": 64.0,
                      "z": 42.25,
                      "visible": true,
                      "createdAtEpochMillis": 500
                    }
                  ],
                  "latestDeath": null
                }
                """);
        Waypoint legacyWaypoint = legacyWaypointData.waypoints().getFirst();
        check(!legacyWaypoint.favorite() && legacyWaypointData.customGroups().isEmpty(),
                "Schema-1 waypoint JSON without optional fields must use safe empty defaults");
        check(!first.favorite()
                        && !Waypoint.create(
                        "Created", 0x112233, "minecraft_map:default", "general",
                        "minecraft:overworld", 1, 2, 3
                ).favorite(),
                "Source-compatible waypoint construction and creation must default favorite to false");
        WaypointGroup persistedGroup = new WaypointGroup(
                "custom-77777777-7777-7777-7777-777777777777",
                "Expedition"
        );
        WaypointData favoriteData = new WaypointData(
                List.of(first.withFavorite(true).withGroup(persistedGroup.id())),
                java.util.Optional.empty(),
                List.of(persistedGroup)
        );
        String favoriteJson = waypointCodec.encode(favoriteData);
        check(favoriteJson.contains("\"schemaVersion\": 1")
                        && favoriteJson.contains("\"favorite\": true")
                        && favoriteJson.contains("\"displayName\": \"Expedition\"")
                        && waypointCodec.decode(favoriteJson).equals(favoriteData),
                "Favorite must round-trip in waypoint schema 1 without changing the schema version");
        WaypointStore favoriteStore = new WaypointStore(profileDirectory.resolve("favorite-roundtrip"));
        favoriteStore.save(favoriteData);
        check(new WaypointStore(profileDirectory.resolve("favorite-roundtrip"))
                        .load().data().equals(favoriteData),
                "Favorite waypoint data must survive an atomic store save and restart load");

        WaypointService service = new WaypointService(new WaypointData(
                List.of(first, second, third),
                java.util.Optional.empty()
        ));
        check(service.query("hub", null, null, null, WaypointService.SortOrder.NAME_ASC).equals(List.of(second)),
                "Waypoint search must cover stable display fields");
        check(service.query(
                "",
                "minecraft:overworld",
                "travel",
                true,
                WaypointService.SortOrder.NAME_ASC
        ).equals(List.of(third)), "Waypoint query must support dimension/group/visibility filters");
        check(service.query(
                "",
                null,
                null,
                null,
                WaypointService.SortOrder.DISTANCE,
                new WaypointService.DistanceOrigin("minecraft:overworld", 0, 0, 0)
        ).equals(List.of(first, third, second)),
                "Distance query must use full XYZ and place other dimensions after the origin dimension");
        WaypointService favoriteOtherDimension = new WaypointService(new WaypointData(
                List.of(first, second.withFavorite(true)),
                java.util.Optional.empty()
        ));
        check(favoriteOtherDimension.query(
                "",
                null,
                null,
                null,
                WaypointService.SortOrder.DISTANCE,
                new WaypointService.DistanceOrigin("minecraft:overworld", 0, 0, 0)
        ).getFirst().id().equals(first.id()),
                "Distance sorting must keep the origin dimension ahead of favorites in other dimensions");
        expectThrows(
                IllegalArgumentException.class,
                () -> service.query("", null, null, null, WaypointService.SortOrder.DISTANCE),
                "Distance sorting without an explicit current position must be rejected"
        );

        verifyCoordinateUtilities(first, second);
        verifyWaypointOrganization(first, second, third);

        DeathPoint older = new DeathPoint("minecraft:overworld", 1, 2, 3, 4_000);
        DeathPoint latest = new DeathPoint("minecraft:the_nether", 7, 8, 9, 5_000);
        service.setLatestDeath(older);
        service.setLatestDeath(latest);
        check(service.latestDeath().orElseThrow().equals(latest), "Only the globally latest death point must remain");
        check(service.batchDelete(Set.of(first.id())) == 1,
                "Batch delete must operate on normal waypoints only");
        check(service.latestDeath().orElseThrow().equals(latest),
                "Batch delete must never remove the latest death point");
        service.undoLastBatch();
        check(service.batchDelete(Set.of(), true) == 1 && service.latestDeath().isEmpty(),
                "Explicitly confirmed batch delete may include the latest death point");
        check(service.undoLastBatch() && service.latestDeath().orElseThrow().equals(latest),
                "Batch delete undo must restore an explicitly included death point");
        check(service.clearLatestDeath().orElseThrow().equals(latest) && service.latestDeath().isEmpty(),
                "Only explicit clear must remove the latest death point without conversion");
        service.setLatestDeath(latest);
        Waypoint converted = service.convertLatestDeath("Recovered Death", 0xAA3322, "minecraft_map:death", "death");
        check(service.latestDeath().isEmpty(), "Converting death must clear the latest death slot");
        check(converted.dimensionId().equals(latest.dimensionId()) && converted.x() == latest.x(),
                "Converted death must preserve dimension and coordinates");

        int hidden = service.batchHide(Set.of(first.id(), third.id()));
        check(hidden == 2 && service.hasUndo(), "Batch hide must create one undo snapshot");
        check(service.query("", null, null, false, WaypointService.SortOrder.NAME_ASC).size() == 2,
                "Batch hide must update all selected waypoints");
        check(service.undoLastBatch(), "Batch hide must be undoable once");
        check(service.query("", null, null, false, WaypointService.SortOrder.NAME_ASC).isEmpty(),
                "Undo must restore waypoint visibility");
        check(!service.undoLastBatch(), "Undo must be single-use");

        service.batchHide(Set.of(first.id()));
        service.closePanel();
        check(service.batchSetVisible(Set.of(first.id()), true) == 1,
                "Batch visibility must support showing hidden waypoints");
        check(service.query("", null, null, false, WaypointService.SortOrder.NAME_ASC).isEmpty(),
                "Batch show must make selected waypoints visible");
        check(service.undoLastBatch()
                        && service.query("", null, null, false, WaypointService.SortOrder.NAME_ASC).size() == 1,
                "Batch show must use the same one-step undo semantics");
        service.batchSetVisible(Set.of(first.id()), true);
        service.closePanel();

        int deleted = service.batchDelete(Set.of(second.id(), converted.id()));
        check(deleted == 2 && service.hasUndo(), "Batch delete must create one undo snapshot");
        check(service.snapshot().waypoints().size() == 2, "Batch delete must remove selected waypoints");
        check(service.undoLastBatch() && service.snapshot().waypoints().size() == 4,
                "Batch delete undo must restore contents and order");
        service.batchHide(Set.of(first.id()));
        service.closePanel();
        check(!service.hasUndo() && !service.undoLastBatch(), "Closing the panel must expire batch undo");

        WaypointStore store = new WaypointStore(profileDirectory);
        WaypointData backupVersion = new WaypointData(List.of(first), java.util.Optional.of(older));
        WaypointData primaryVersion = service.snapshot();
        store.save(backupVersion);
        store.save(primaryVersion);
        Files.writeString(store.file(), "[]", StandardCharsets.UTF_8);
        WaypointStore.LoadResult recovered = new WaypointStore(profileDirectory).load();
        check(recovered.recoveredFromBackup(), "Corrupt waypoint primary must recover from backup");
        check(!recovered.repairPending(), "Successful waypoint repair must not remain write-blocked");
        check(recovered.data().equals(backupVersion), "Recovered waypoint data must match the latest valid backup");

        String persisted = Files.readString(store.file(), StandardCharsets.UTF_8);
        check(!persisted.contains("playerX") && !persisted.contains("playerPosition"),
                "Waypoint data must not persist player position fields");
        check(persisted.contains("dimensionId") && persisted.contains("createdAtEpochMillis"),
                "Waypoint data must persist stable query/sort fields");

        expectThrows(
                IllegalArgumentException.class,
                () -> waypoint(
                        "44444444-4444-4444-4444-444444444444",
                        "Escape",
                        "bad",
                        "minecraft:../escape",
                        0,
                        0,
                        0,
                        0
                ),
                "Waypoint dimension traversal must be rejected"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> new Waypoint(
                        UUID.randomUUID(),
                        "Too Far",
                        0,
                        "minecraft_map:default",
                        "",
                        "minecraft:overworld",
                        30_000_001,
                        0,
                        0,
                        true,
                        0
                ),
                "Waypoint coordinates must be bounded"
        );
    }

    private static void verifyCoordinateUtilities(Waypoint first, Waypoint otherDimension) {
        CoordinateParser.Coordinates mixed = CoordinateParser.parse(" 12.5, -64 30.25 ");
        check(mixed.equals(new CoordinateParser.Coordinates(12.5, -64, 30.25)),
                "Coordinate parsing must accept mixed comma and whitespace separators");
        CoordinateParser.Coordinates boundary = CoordinateParser.parse("-30000000, 0, +30000000");
        check(boundary.x() == -30_000_000.0D && boundary.z() == 30_000_000.0D,
                "Coordinate parsing must accept the inclusive supported world boundary");
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("1 2"),
                "Coordinate parsing must reject a missing axis"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("1,2,3,4"),
                "Coordinate parsing must reject additional values"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("NaN,0,0"),
                "Coordinate parsing must reject non-finite values"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("--1,2,3"),
                "Coordinate parsing must reject malformed signs"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("30000000.01,0,0"),
                "Coordinate parsing must reject values outside the supported world boundary"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> CoordinateParser.parse("1".repeat(CoordinateParser.MAX_INPUT_LENGTH + 1)),
                "Coordinate parsing input must have a hard length bound"
        );

        Waypoint verticalOutside = waypoint(
                "55555555-5555-5555-5555-555555555555",
                "Vertical",
                "general",
                first.dimensionId(),
                first.x(),
                first.y() + 1.01D,
                first.z(),
                6_000
        );
        Waypoint samePositionOtherDimension = waypoint(
                "66666666-6666-6666-6666-666666666666",
                "Other Dimension",
                "general",
                otherDimension.dimensionId(),
                first.x(),
                first.y(),
                first.z(),
                7_000
        );
        DuplicateWaypointFinder.Match nearby = DuplicateWaypointFinder.findDuplicate(
                List.of(first, verticalOutside, samePositionOtherDimension),
                first.dimensionId(),
                first.x() + 0.5D,
                first.y() + 0.5D,
                first.z() + 0.5D
        ).orElseThrow();
        check(nearby.waypoint().equals(first)
                        && nearby.distanceBlocks() < DuplicateWaypointFinder.MAX_DUPLICATE_DISTANCE_BLOCKS,
                "Duplicate detection must use nearest full-XYZ Euclidean distance in the same dimension");
        check(DuplicateWaypointFinder.findDuplicate(
                List.of(first),
                first.dimensionId(),
                first.x() + 1.0D,
                first.y(),
                first.z()
        ).orElseThrow().distanceBlocks() == 1.0D,
                "Duplicate detection must include the exact one-block boundary");
        check(DuplicateWaypointFinder.findDuplicate(
                List.of(verticalOutside, samePositionOtherDimension),
                first.dimensionId(),
                first.x(),
                first.y(),
                first.z()
        ).isEmpty(),
                "Same XZ outside full-XYZ range and other-dimension points must not be duplicates");
        check(DuplicateWaypointFinder.findDuplicate(
                List.of(first),
                first.dimensionId(),
                first.x(),
                first.y(),
                first.z(),
                first.id()
        ).isEmpty(),
                "Duplicate detection must support excluding the waypoint currently being edited");
    }

    private static void verifyWaypointOrganization(
            Waypoint first,
            Waypoint second,
            Waypoint third
    ) {
        WaypointService service = new WaypointService(new WaypointData(
                List.of(first, second, third),
                java.util.Optional.empty()
        ));
        Set<UUID> selected = Set.of(first.id(), third.id());

        check(service.batchSetGroup(selected, "expedition") == 2 && service.hasUndo(),
                "Batch group changes must update every selected waypoint with one undo snapshot");
        check(service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(waypoint -> waypoint.group().equals("expedition")),
                "Batch group changes must persist the validated group ID");
        check(service.undoLastBatch() && !service.undoLastBatch(),
                "Batch group changes must provide one single-use undo");

        check(service.batchSetColor(selected, 0x123456) == 2,
                "Batch color changes must update every selected waypoint");
        check(service.batchSetFavorite(Set.of(third.id()), true) == 1,
                "Batch favorite changes must update selected waypoints");
        check(service.query("", null, null, null, WaypointService.SortOrder.NAME_ASC)
                        .getFirst().id().equals(third.id()),
                "Favorite waypoints must stay pinned ahead of the requested secondary sort order");
        check(service.undoLastBatch()
                        && !service.snapshot().waypoints().stream()
                        .filter(waypoint -> waypoint.id().equals(third.id()))
                        .findFirst().orElseThrow().favorite()
                        && service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(waypoint -> waypoint.colorRgb() == 0x123456),
                "The latest batch must replace the one undo slot without undoing an earlier committed batch");
        check(!service.undoLastBatch(), "The shared batch undo slot must remain single-use");

        check(service.batchToggleFavorite(selected) == 2
                        && service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(Waypoint::favorite),
                "Batch favorite toggle must invert every selected waypoint");
        check(service.undoLastBatch(), "Batch favorite toggle must be undoable");

        WaypointGroup customGroup = service.createGroup("Temporary");
        check(customGroup.id().startsWith("custom-")
                        && service.customGroups().equals(List.of(customGroup)),
                "Creating a custom group must assign stable bounded metadata");
        WaypointGroup renamedGroup = service.renameGroup(customGroup.id(), "Renamed Group");
        check(renamedGroup.displayName().equals("Renamed Group")
                        && service.customGroups().equals(List.of(renamedGroup)),
                "Custom group display names must be editable without changing the stable ID");
        check(service.batchSetGroup(selected, customGroup.id()) == 2,
                "Custom group membership must use the stable generated ID");
        service.closePanel();
        check(service.deleteGroup(customGroup.id()) == 2 && service.hasUndo(),
                "Deleting a custom group must migrate every member to general with one undo snapshot");
        check(service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(waypoint -> waypoint.group().equals(WaypointService.GENERAL_GROUP)),
                "Deleted custom-group members must move to the stable general group");
        check(service.undoLastBatch()
                        && service.customGroups().equals(List.of(renamedGroup))
                        && service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(waypoint -> waypoint.group().equals(customGroup.id())),
                "Undo must restore custom-group metadata and membership after group deletion");
        check(service.batchSetGroup(selected, "legacy-derived") == 2,
                "Legacy directly authored group strings must remain supported");
        service.closePanel();
        check(service.deleteGroup("legacy-derived") == 2
                        && service.undoLastBatch()
                        && service.snapshot().waypoints().stream()
                        .filter(waypoint -> selected.contains(waypoint.id()))
                        .allMatch(waypoint -> waypoint.group().equals("legacy-derived")),
                "Derived legacy groups must remain deletable and undoable without metadata");
        WaypointGroup emptyGroup = service.createGroup("Empty Group");
        check(service.deleteGroup(emptyGroup.id()) == 1
                        && service.customGroups().stream().noneMatch(group -> group.id().equals(emptyGroup.id()))
                        && service.undoLastBatch()
                        && service.customGroups().stream().anyMatch(group -> group.id().equals(emptyGroup.id())),
                "Empty custom groups must remain persistent, deletable, and undoable");
        service.closePanel();
        check(service.deleteGroup(WaypointService.GENERAL_GROUP) == 0
                        && service.deleteGroup("base") == 0
                        && !service.hasUndo(),
                "Fixed groups must not be deletable");

        Waypoint resolvedGroupWaypoint = new Waypoint(
                UUID.fromString("88888888-8888-8888-8888-888888888888"),
                "Resolved Group", 0x123456, "minecraft_map:marker", "Field Team",
                "minecraft:overworld", 8, 70, 8, true, false, 9_000
        );
        Waypoint storedResolvedGroup = service.putResolvingGroup(resolvedGroupWaypoint);
        check(storedResolvedGroup.group().startsWith("custom-")
                        && service.customGroups().stream().anyMatch(group -> group.id().equals(storedResolvedGroup.group())
                        && group.displayName().equals("Field Team")),
                "A new display name and its waypoint must commit with one stable custom-group ID");
        Waypoint secondResolvedGroup = new Waypoint(
                UUID.fromString("99999999-8888-8888-8888-888888888888"),
                "Resolved Group 2", 0x654321, "minecraft_map:marker", "field team",
                "minecraft:overworld", 9, 70, 9, true, false, 9_001
        );
        check(service.putResolvingGroup(secondResolvedGroup).group().equals(storedResolvedGroup.group())
                        && service.customGroups().stream()
                        .filter(group -> group.displayName().equals("Field Team")).count() == 1,
                "Existing custom-group display names must resolve case-insensitively without duplicates");

        WaypointData beforeInvalidBatch = service.snapshot();
        expectThrows(
                IllegalArgumentException.class,
                () -> service.batchSetColor(selected, 0x1000000),
                "Out-of-range batch colors must be rejected before mutation"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> service.batchSetGroup(selected, "x".repeat(65)),
                "Overlong batch group IDs must be rejected before mutation"
        );
        expectThrows(
                IllegalArgumentException.class,
                () -> service.batchSetGroup(
                        Set.of(first.id(), UUID.fromString("99999999-9999-9999-9999-999999999999")),
                        WaypointService.GENERAL_GROUP
                ),
                "A stale batch target must reject the entire mutation"
        );
        Set<UUID> oversizedSelection = new java.util.HashSet<>();
        for (int index = 0; index <= 10_000; index++) {
            oversizedSelection.add(new UUID(0L, index));
        }
        expectThrows(
                IllegalArgumentException.class,
                () -> service.batchSetFavorite(oversizedSelection, true),
                "Batch selections above the waypoint hard limit must be rejected before mutation"
        );
        List<WaypointGroup> oversizedGroups = new java.util.ArrayList<>();
        for (int index = 0; index <= WaypointData.MAX_CUSTOM_GROUPS; index++) {
            oversizedGroups.add(new WaypointGroup(
                    "custom-00000000-0000-0000-0000-" + String.format("%012x", index),
                    "Group " + index
            ));
        }
        expectThrows(
                IllegalArgumentException.class,
                () -> new WaypointData(List.of(), java.util.Optional.empty(), oversizedGroups),
                "Custom group metadata must have a hard count limit"
        );
        check(service.snapshot().equals(beforeInvalidBatch) && !service.hasUndo(),
                "Invalid batch inputs must not partially mutate waypoints or create undo state");

        List<Waypoint> capacityWaypoints = new java.util.ArrayList<>(10_000);
        for (int index = 0; index < 10_000; index++) {
            capacityWaypoints.add(new Waypoint(
                    new UUID(7L, index + 1L), "Capacity " + index, 0x112233,
                    "minecraft_map:marker", WaypointService.GENERAL_GROUP, "minecraft:overworld",
                    index, 64, 0, true, false, index
            ));
        }
        WaypointService fullService = new WaypointService(new WaypointData(
                capacityWaypoints, java.util.Optional.empty()
        ));
        WaypointData fullBefore = fullService.snapshot();
        expectThrows(
                IllegalStateException.class,
                () -> fullService.putResolvingGroup(new Waypoint(
                        new UUID(8L, 1L), "Overflow", 0x445566, "minecraft_map:marker", "Orphan Group",
                        "minecraft:overworld", 0, 64, 0, true, false, 10_001
                )),
                "A full waypoint store must reject a new point before creating custom-group metadata"
        );
        check(fullService.snapshot().equals(fullBefore) && fullService.customGroups().isEmpty(),
                "A failed resolved-group write must leave waypoints and custom-group metadata unchanged");
    }

    private static Waypoint waypoint(
            String id,
            String name,
            String group,
            String dimension,
            double x,
            double y,
            double z,
            long createdAt
    ) {
        return new Waypoint(
                UUID.fromString(id),
                name,
                0x55AAFF,
                "minecraft_map:default",
                group,
                dimension,
                x,
                y,
                z,
                true,
                createdAt
        );
    }

    private static void verifyNoServerAddressLeak(Path root, String rawAddress) throws IOException {
        String needle = rawAddress.toLowerCase(java.util.Locale.ROOT);
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                check(!path.toString().toLowerCase(java.util.Locale.ROOT).contains(needle),
                        "Server address must not appear in a file path");
                byte[] bytes = Files.readAllBytes(path);
                String content = new String(bytes, StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
                check(!content.contains(needle), "Server address must not appear in persisted content");
            }
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static <T extends Throwable> void expectThrows(
            Class<T> expected,
            CheckedRunnable runnable,
            String message
    ) {
        checks++;
        try {
            runnable.run();
        } catch (Throwable failure) {
            if (expected.isInstance(failure)) {
                return;
            }
            throw new AssertionError(message + ": wrong exception " + failure, failure);
        }
        throw new AssertionError(message + ": no exception");
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
