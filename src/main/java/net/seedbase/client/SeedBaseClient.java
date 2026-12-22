package net.seedbase.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.seedbase.command.SeedBaseCommand;
import net.seedbase.config.CompletedManager;
import net.seedbase.config.SeedConfigManager;
import net.seedbase.core.BiomeMapProvider;
import net.seedbase.core.SearchPool;
import net.seedbase.core.SeedManager;
import net.seedbase.core.ServerRules;
import net.seedbase.core.StructureDiskCache;
import net.seedbase.gui.BiomeTileManager;
import net.seedbase.gui.MinimapHudRenderer;
import net.seedbase.gui.SeedMapScreen;
import net.seedbase.gui.SurfaceMapManager;
import net.seedbase.gui.scene.MapScene;
import net.seedbase.waypoint.WaypointHudRenderer;

public class SeedBaseClient implements ClientModInitializer {
    public static final KeyMapping.Category SEEDBASE_CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath("seedbase", "category")
    );

    public static KeyMapping openMapKey;
    public static KeyMapping toggleMinimapKey;

    @Override
    public void onInitializeClient() {
        openMapKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.seedbase.open_map",
                InputConstants.KEY_B,
                SEEDBASE_CATEGORY
        ));

        toggleMinimapKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.seedbase.toggle_minimap",
                InputConstants.KEY_N,
                SEEDBASE_CATEGORY
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            MapScene.getInstance().tick();
            BiomeTileManager.getInstance().tick();
            SearchPool.releaseWhenIdle();
            while (openMapKey.consumeClick()) {
                if (client.gui.screen() == null) {
                    client.setScreenAndShow(new SeedMapScreen());
                }
            }

            while (toggleMinimapKey.consumeClick()) {
                if (!ServerRules.allows(ServerRules.Feature.MINIMAP)) {
                    if (client.player != null) {
                        client.player.sendOverlayMessage(Component.literal("§6[SeedBase] §fThis server has turned off the minimap"));
                    }
                    continue;
                }
                boolean enabled = SeedConfigManager.toggleMinimap();
                if (client.player != null) {
                    client.player.sendOverlayMessage(
                            Component.literal("§6[SeedBase] §fMinimap: " + (enabled ? "§aEnabled" : "§cDisabled"))
                    );
                }
            }
        });

        ServerRulesListener.register();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            ServerRules.reset();
            // A world that was previewed just before has to be searched again, this time for keeps.
            StructureDiskCache.keepOffDisk(0L);
            StructureDiskCache.getInstance().clearHotMemoryCache();
            SeedManager.getInstance().updateWorldContext(client);
            BiomeTileManager.getInstance().invalidate();
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ServerRules.reset();
            SeedManager.getInstance().onDisconnect();
            SeedMapScreen.clearSessionCache();
            BiomeMapProvider.getInstance().invalidate();
            BiomeTileManager.getInstance().invalidate();
            SurfaceMapManager.getInstance().clear();
            MapScene.getInstance().release();
        });

        CompletedManager.getInstance();
        SeedManager.getInstance();

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("seedbase", "minimap_hud"),
                new MinimapHudRenderer()
        );

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("seedbase", "waypoint_hud"),
                new WaypointHudRenderer()
        );

        SeedBaseCommand.register();
    }
}
