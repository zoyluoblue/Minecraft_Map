package com.zoyluo.minecraftmap;

import com.zoyluo.minecraftmap.client.render.MapHudRenderer;
import com.zoyluo.minecraftmap.client.render.WaypointWorldRenderer;
import com.zoyluo.minecraftmap.client.runtime.ClientSessionEventBridge;
import com.zoyluo.minecraftmap.client.runtime.RuntimeMapController;
import com.zoyluo.minecraftmap.client.screen.ProfileManagerScreen;
import com.zoyluo.minecraftmap.client.screen.CoordinateManagerScreen;
import com.zoyluo.minecraftmap.client.screen.SettingsScreen;
import com.zoyluo.minecraftmap.client.screen.WorldMapScreen;
import com.zoyluo.minecraftmap.client.ui.MapUiModel;
import com.zoyluo.minecraftmap.config.MapConfigStore;
import com.zoyluo.minecraftmap.config.MinimapShortcutAction;
import com.zoyluo.minecraftmap.input.MapInputRouter;
import com.zoyluo.minecraftmap.input.MapScreenActions;
import com.zoyluo.minecraftmap.input.ShortcutBindings;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ConfirmScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.resource.ResourceManager;
import net.minecraft.resource.ResourceType;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import java.nio.file.Path;
import java.util.Objects;

/** Client-only entrypoint and lifecycle owner. */
public final class MinecraftMapClient implements ClientModInitializer, MapScreenActions {
    private static final String FAIR_PLAY_COMMAND = "minecraft-map";
    private static MinecraftMapClient instance;

    private MinecraftClient client;
    private ClientSessionEventBridge sessionEvents;
    private RuntimeMapController controller;
    private MapInputRouter input;
    private MapHudRenderer hudRenderer;
    private WaypointWorldRenderer waypointRenderer;
    private long pendingFairPlayOperationId;
    private ShortcutBindings cachedShortcutBindings = ShortcutBindings.defaults();

    @Override
    public void onInitializeClient() {
        if (instance != null) {
            throw new IllegalStateException("Minecraft Map client entrypoint initialized twice");
        }
        instance = this;
        client = MinecraftClient.getInstance();
        Path dataRoot = FabricLoader.getInstance().getConfigDir().resolve(MapConstants.MOD_ID);
        cachedShortcutBindings = loadGlobalShortcutBindings(dataRoot);
        sessionEvents = new ClientSessionEventBridge(client, dataRoot).register();
        controller = new RuntimeMapController(client, sessionEvents, this::openRecoveryConfirmation);
        input = new MapInputRouter(
                this,
                this::currentShortcutBindings,
                this::shortcutCaptureActive
        );
        hudRenderer = new MapHudRenderer(client, controller);
        waypointRenderer = new WaypointWorldRenderer(controller);

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, eventClient) -> handleDisconnect(eventClient));
        ClientLifecycleEvents.CLIENT_STOPPING.register(eventClient -> {
            if (eventClient == client) {
                hudRenderer.close();
                controller.resetTransientState();
                pendingFairPlayOperationId = 0L;
                input.reset();
            }
        });
        HudRenderCallback.EVENT.register((context, tickCounter) -> hudRenderer.render(context, tickCounter));
        WorldRenderEvents.AFTER_ENTITIES.register(context -> waypointRenderer.render(context));
        registerClientCommand();
        registerResourceReload();
    }

    private void handleDisconnect(MinecraftClient eventClient) {
        if (eventClient != client) {
            return;
        }
        if (!eventClient.isOnThread()) {
            // Fabric may publish DISCONNECT from the Netty event loop. Every controller/input/HUD
            // mutation below belongs to the render thread, just like ClientSessionEventBridge.
            eventClient.execute(() -> handleDisconnect(eventClient));
            return;
        }
        controller.resetTransientState();
        pendingFairPlayOperationId = 0L;
        input.reset();
        hudRenderer.close();
    }

    public static Screen createSettingsScreen(Screen parent) {
        MinecraftMapClient current = requireInstance();
        return new SettingsScreen(parent, current.controller);
    }

    public static Screen createWorldMapScreen(Screen parent) {
        MinecraftMapClient current = requireInstance();
        return new WorldMapScreen(parent, current.controller);
    }

    public static Screen createCoordinateManagerScreen(Screen parent) {
        MinecraftMapClient current = requireInstance();
        return new CoordinateManagerScreen(parent, current.controller);
    }

    @Override
    public boolean owns(Screen screen) {
        return screen instanceof WorldMapScreen
                || screen instanceof CoordinateManagerScreen
                || screen instanceof SettingsScreen
                || screen instanceof ProfileManagerScreen;
    }

    @Override
    public void toggleWorldMap() {
        if (client.currentScreen instanceof WorldMapScreen worldMap) {
            worldMap.close();
            return;
        }
        client.setScreen(createWorldMapScreen(null));
    }

    @Override
    public void toggleSettings() {
        if (client.currentScreen instanceof SettingsScreen settings) {
            settings.close();
            return;
        }
        Screen parent = owns(client.currentScreen) ? client.currentScreen : null;
        client.setScreen(createSettingsScreen(parent));
    }

    @Override
    public void toggleCoordinateManager() {
        if (client.currentScreen instanceof CoordinateManagerScreen manager) {
            manager.close();
            return;
        }
        Screen parent = owns(client.currentScreen) ? client.currentScreen : null;
        client.setScreen(createCoordinateManagerScreen(parent));
    }

    @Override
    public void adjustMinimap(MinimapShortcutAction action) {
        controller.adjustMinimap(action);
    }

    private void tick(MinecraftClient eventClient) {
        if (eventClient != client) {
            return;
        }
        if (controller.session().isOpen()) {
            cachedShortcutBindings = controller.session().config().controls();
        }
        input.tick(eventClient);
        if (controller.session().isOpen()) {
            boolean mapPresentationActive = controller.session().config().minimap().enabled()
                    || owns(eventClient.currentScreen);
            controller.session().setPresentationActive(mapPresentationActive);
            controller.tick();
        }
        pollFairPlayCompletion();
        sessionEvents.pollOpenOutcome().ifPresent(this::handleOpenOutcome);
    }

    private ShortcutBindings currentShortcutBindings() {
        if (controller != null && controller.session().isOpen()) {
            cachedShortcutBindings = controller.session().config().controls();
        }
        return cachedShortcutBindings;
    }

    private boolean shortcutCaptureActive() {
        return client != null
                && client.currentScreen instanceof SettingsScreen settings
                && settings.isCapturingShortcut();
    }

    private static ShortcutBindings loadGlobalShortcutBindings(Path dataRoot) {
        try {
            return new MapConfigStore(dataRoot.resolve("global")).load().config().controls();
        } catch (java.io.IOException | RuntimeException ignored) {
            return ShortcutBindings.defaults();
        }
    }

    private void pollFairPlayCompletion() {
        if (pendingFairPlayOperationId == 0L || client.player == null) {
            return;
        }
        controller.consumeConfigActionResult(pendingFairPlayOperationId).ifPresent(completion -> {
            pendingFairPlayOperationId = 0L;
            client.player.sendMessage(actionFeedback(completion.result()), false);
        });
    }

    private void handleOpenOutcome(ClientSessionEventBridge.OpenOutcome outcome) {
        if (outcome.status() == ClientSessionEventBridge.OpenStatus.RECOVERY_REQUIRED) {
            if (client.player != null) {
                MutableText action = Text.translatable("message.minecraft_map.recovery_required.action")
                        .styled(style -> style
                                .withColor(Formatting.GOLD)
                                .withUnderline(true)
                                .withClickEvent(new ClickEvent(
                                        ClickEvent.Action.RUN_COMMAND,
                                        "/" + FAIR_PLAY_COMMAND + " recover"
                                )));
                client.player.sendMessage(
                        Text.translatable("message.minecraft_map.recovery_required").append(action),
                        false
                );
            }
            return;
        }
        if (outcome.status() == ClientSessionEventBridge.OpenStatus.FAILED) {
            if (client.player != null) {
                client.player.sendMessage(Text.translatable(
                        "message.minecraft_map.open_failed",
                        outcome.stableCode()
                ), false);
            }
            return;
        }
        if (!outcome.firstUseWarning() || client.player == null) {
            return;
        }
        MutableText action = Text.translatable("message.minecraft_map.rules_warning.enable_fair_play")
                .styled(style -> style
                        .withColor(Formatting.AQUA)
                        .withUnderline(true)
                        .withClickEvent(new ClickEvent(
                                ClickEvent.Action.RUN_COMMAND,
                                "/" + FAIR_PLAY_COMMAND + " fair-play"
                        )));
        client.player.sendMessage(
                Text.translatable("message.minecraft_map.rules_warning").append(action),
                false
        );
        controller.markRulesWarningShown();
    }

    private void registerClientCommand() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommandManager.literal(FAIR_PLAY_COMMAND)
                        .then(ClientCommandManager.literal("fair-play").executes(context -> {
                            MapUiModel.ConfigActionStart start = controller.enableFairPlayWithReceipt();
                            MapUiModel.ActionResult result = start.result();
                            Text feedback = actionFeedback(result);
                            start.operation().ifPresent(operation ->
                                    pendingFairPlayOperationId = operation.operationId());
                            if (result.status() == MapUiModel.Status.ERROR) {
                                context.getSource().sendError(feedback);
                                return 0;
                            }
                            context.getSource().sendFeedback(feedback);
                            return start.operation().isPresent()
                                    || result.status() == MapUiModel.Status.SUCCESS ? 1 : 0;
                        }))
                        .then(ClientCommandManager.literal("recover").executes(context -> {
                            if (!sessionEvents.hasPendingRecovery()) {
                                context.getSource().sendError(Text.translatable(
                                        "message.minecraft_map.recovery.none"
                                ));
                                return 0;
                            }
                            openRecoveryConfirmation();
                            return 1;
                        }))
        ));
    }

    private static Text actionFeedback(MapUiModel.ActionResult result) {
        return result.message()
                .<Text>map(message -> Text.translatable(
                        message.translationKey(),
                        message.arguments().toArray()
                ))
                .orElseGet(() -> Text.translatable(result.status().translationKey()));
    }

    private void openRecoveryConfirmation() {
        Screen returnScreen = client.currentScreen;
        client.setScreen(new ConfirmScreen(
                confirmed -> {
                    client.setScreen(returnScreen);
                    if (!confirmed) {
                        sendRecoveryFeedback(
                                "message.minecraft_map.recovery.cancelled",
                                Formatting.YELLOW
                        );
                        return;
                    }
                    ClientSessionEventBridge.RecoveryConfirmation result = sessionEvents.confirmRecovery();
                    switch (result) {
                        case COMPLETED -> sendRecoveryFeedback(
                                "message.minecraft_map.recovery.completed",
                                Formatting.GREEN
                        );
                        case RETRYING -> sendRecoveryFeedback(
                                "message.minecraft_map.recovery.retrying",
                                Formatting.YELLOW
                        );
                        case NONE -> sendRecoveryFeedback(
                                "message.minecraft_map.recovery.none",
                                Formatting.YELLOW
                        );
                        case FAILED -> sendRecoveryFeedback(
                                "message.minecraft_map.recovery.failed",
                                Formatting.RED
                        );
                    }
                },
                Text.translatable("message.minecraft_map.recovery.confirm.title"),
                Text.translatable("message.minecraft_map.recovery.confirm.message"),
                Text.translatable("message.minecraft_map.recovery.confirm.accept"),
                Text.translatable("message.minecraft_map.recovery.confirm.cancel")
        ));
    }

    private void sendRecoveryFeedback(String translationKey, Formatting formatting) {
        if (client.player != null) {
            client.player.sendMessage(Text.translatable(translationKey).formatted(formatting), false);
        }
    }

    private void registerResourceReload() {
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(
                new SimpleSynchronousResourceReloadListener() {
                    @Override
                    public Identifier getFabricId() {
                        return Identifier.of(MapConstants.MOD_ID, "dynamic_map_textures");
                    }

                    @Override
                    public void reload(ResourceManager manager) {
                        client.execute(MinecraftMapClient.this::invalidateDynamicTextures);
                    }
                }
        );
    }

    private void invalidateDynamicTextures() {
        hudRenderer.close();
        if (client.currentScreen instanceof WorldMapScreen worldMap) {
            worldMap.invalidateMapTexture();
        } else if (client.currentScreen instanceof SettingsScreen settings) {
            settings.invalidateMapTexture();
        }
    }

    private static MinecraftMapClient requireInstance() {
        return Objects.requireNonNull(instance, "Minecraft Map client entrypoint is not initialized");
    }
}
