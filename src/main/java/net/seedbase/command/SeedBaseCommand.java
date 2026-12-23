package net.seedbase.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.seedbase.core.SeedManager;
import net.seedbase.core.ServerRules;
import net.seedbase.core.StructureCalculator;
import net.seedbase.core.StructureCalculator.StructureLocation;
import net.seedbase.core.StructureType;
import net.seedbase.gui.SeedMapScreen;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SeedBaseCommand {
    private static final ExecutorService LOCATE_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SeedBase-LocateWorker");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean LOCATE_RUNNING = new AtomicBoolean(false);

    private SeedBaseCommand() {}

    private static boolean seedMapTurnedOff(FabricClientCommandSource source) {
        if (ServerRules.allows(ServerRules.Feature.SEED_MAP)) return false;
        source.sendError(Component.literal("§c[SeedBase] This server has turned off the seed map."));
        return true;
    }

    /** Runs on the client thread once a background {@code /seedbase locate} search is done. */
    private static void reportLocate(Minecraft client, FabricClientCommandSource source, long seed, StructureType type,
                                     int originX, int originZ, StructureLocation loc, Throwable error) {
        if (client.player == null) {
            return;
        }
        if (SeedManager.getInstance().getActiveSeed() != seed) {
            source.sendFeedback(Component.literal("§e[SeedBase] The seed changed during the search, so the " + type.getDisplayName() + " result was discarded."));
            return;
        }
        if (error != null) {
            source.sendError(Component.literal("§c[SeedBase] Could not search for " + type.getDisplayName() + ": " + error));
            return;
        }
        if (loc == null) {
            source.sendFeedback(Component.literal("§e[SeedBase] No " + type.getDisplayName() + " found within 8000 blocks radius."));
            return;
        }
        long dist = loc.horizontalDistanceTo(originX, originZ);

        int tpY = loc.blockY();
        if (loc.type() == StructureType.END_CITY) {
            tpY = loc.displayName().toLowerCase(java.util.Locale.ROOT).contains("with ship")
                    ? (loc.blockY() - 1)
                    : (loc.blockY() + 1);
        }
        int finalTpY = tpY;
        MutableComponent msg = Component.literal("§6[SeedBase] §fNearest " + loc.displayName() + ": §b[" + loc.blockX() + ", " + loc.blockY() + ", " + loc.blockZ() + "] §7(" + dist + " blocks)");
        MutableComponent tpBtn = Component.literal(" §a§l[CLICK TO TELEPORT]")
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent.SuggestCommand(String.format("/tp @s %d %d %d", loc.blockX(), finalTpY, loc.blockZ())))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("§7Click to paste teleport command into chat."))));
        msg.append(tpBtn);
        source.sendFeedback(msg);

        net.seedbase.waypoint.WaypointManager.getInstance().setWaypoint(
                type, loc.displayName(), loc.blockX(), loc.blockY(), loc.blockZ(), type.getDimension()
        );
        source.sendFeedback(Component.literal("§a[SeedBase] In-world waypoint marker set to " + loc.displayName() + "!"));
    }

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(
                ClientCommands.literal("seedbase")
                    .executes(ctx -> {
                        Minecraft client = Minecraft.getInstance();
                        client.execute(() -> client.setScreenAndShow(new SeedMapScreen()));
                        return 1;
                    })
                    .then(ClientCommands.literal("map")
                        .executes(ctx -> {
                            Minecraft client = Minecraft.getInstance();
                            client.execute(() -> client.setScreenAndShow(new SeedMapScreen()));
                            return 1;
                        })
                    )
                    .then(ClientCommands.literal("scan")
                        .executes(ctx -> {
                            Minecraft client = Minecraft.getInstance();
                            if (client.getSingleplayerServer() != null) {
                                boolean success = SeedManager.getInstance().scanSingleplayerSeed(client);
                                if (success) {
                                    long seed = SeedManager.getInstance().getActiveSeed();
                                    ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Seed successfully retrieved from singleplayer world: §e" + seed));
                                } else {
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Could not read seed from singleplayer world."));
                                }
                            } else {
                                ctx.getSource().sendFeedback(Component.literal("§c[SeedBase] Automatic scan is only available in Singleplayer."));
                                ctx.getSource().sendFeedback(Component.literal("§e[SeedBase] On multiplayer servers, please enter the seed manually via §b/seedbase seed <value>§e or click 'Set Seed' in the Map GUI."));
                            }
                            return 1;
                        })
                    )
                    .then(ClientCommands.literal("clear")
                        .executes(ctx -> {
                            SeedManager.getInstance().clearActiveSeed();
                            ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Cleared active and cached seed."));
                            return 1;
                        })
                    )
                    .then(ClientCommands.literal("waypoint")
                        .then(ClientCommands.literal("clear")
                            .executes(ctx -> {
                                net.seedbase.waypoint.WaypointManager.getInstance().clearWaypoint();
                                ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Waypoint marker cleared."));
                                return 1;
                            })
                        )
                    )
                    .then(ClientCommands.literal("wp")
                        .then(ClientCommands.literal("clear")
                            .executes(ctx -> {
                                net.seedbase.waypoint.WaypointManager.getInstance().clearWaypoint();
                                ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Waypoint marker cleared."));
                                return 1;
                            })
                        )
                    )
                    .then(ClientCommands.literal("minimap")
                        .executes(ctx -> {
                            boolean enabled = net.seedbase.config.SeedConfigManager.toggleMinimap();
                            ctx.getSource().sendFeedback(Component.literal("§6[SeedBase] §fMinimap: " + (enabled ? "§aEnabled" : "§cDisabled")));
                            return 1;
                        })
                        .then(ClientCommands.literal("on")
                            .executes(ctx -> {
                                net.seedbase.config.SeedConfigManager.setMinimapEnabled(true);
                                ctx.getSource().sendFeedback(Component.literal("§6[SeedBase] §fMinimap: §aEnabled"));
                                return 1;
                            })
                        )
                        .then(ClientCommands.literal("off")
                            .executes(ctx -> {
                                net.seedbase.config.SeedConfigManager.setMinimapEnabled(false);
                                ctx.getSource().sendFeedback(Component.literal("§6[SeedBase] §fMinimap: §cDisabled"));
                                return 1;
                            })
                        )
                    )
                    .then(ClientCommands.literal("seed")
                        .executes(ctx -> {
                            if (seedMapTurnedOff(ctx.getSource())) return 0;
                            long seed = SeedManager.getInstance().getActiveSeed();
                            if (seed == 0L) {
                                ctx.getSource().sendFeedback(Component.literal("§c[SeedBase] Seed is not set. Use §e/seedbase seed <value>§c or click 'Set Seed' in the Map."));
                            } else {
                                ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Current active seed: §e" + seed));
                            }
                            return 1;
                        })
                        .then(ClientCommands.literal("clear")
                            .executes(ctx -> {
                                SeedManager.getInstance().clearActiveSeed();
                                ctx.getSource().sendFeedback(Component.literal("§a[SeedBase] Cleared active and cached seed."));
                                return 1;
                            })
                        )
                        .then(ClientCommands.argument("value", StringArgumentType.string())
                            .executes(ctx -> {
                                if (seedMapTurnedOff(ctx.getSource())) return 0;
                                String value = StringArgumentType.getString(ctx, "value").trim();
                                long seed;
                                try {
                                    seed = Long.parseLong(value);
                                } catch (NumberFormatException e) {
                                    seed = value.hashCode();
                                }
                                if (seed == 0L) {
                                    // 0 means "no seed" throughout SeedBase, so it can never be applied or saved (#47).
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Seed 0 is not supported. The current seed was not changed."));
                                    return 0;
                                }
                                boolean resetCompleted = SeedManager.getInstance().switchActiveSeed(seed, true);
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§a[SeedBase] Seed successfully set to: §e" + seed
                                                + (resetCompleted ? " §7(saved, completed markers cleared)" : " §7(saved)")
                                ));
                                return 1;
                            })
                        )
                    )
                    .then(ClientCommands.literal("locate")
                        .then(ClientCommands.argument("structure", StringArgumentType.string())
                            .suggests((ctx, builder) -> {
                                // Brigadier does not filter suggestions itself; match like vanilla, at the start or after '_'.
                                String typed = builder.getRemainingLowerCase();
                                for (StructureType type : StructureType.values()) {
                                    String id = type.getId();
                                    if (type != StructureType.BIOME && (id.startsWith(typed) || id.contains("_" + typed))) {
                                        builder.suggest(id);
                                    }
                                }
                                return builder.buildFuture();
                            })
                            .executes(ctx -> {
                                String strId = StringArgumentType.getString(ctx, "structure");
                                StructureType type = StructureType.fromId(strId);
                                if (type == null) {
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Unknown structure: " + strId));
                                    return 0;
                                }
                                if (type == StructureType.BIOME) {
                                    // BIOME is only the map's pin type for picked biomes; it has no structure locator (#50).
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Biomes can't be located with this command. Open the map and pick them in the Biomes set of the structure list to pin them."));
                                    return 0;
                                }

                                if (seedMapTurnedOff(ctx.getSource())) return 0;
                                long seed = SeedManager.getInstance().getActiveSeed();
                                if (seed == 0L) {
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Please set the world seed first via /seedbase seed <value>."));
                                    return 0;
                                }

                                Minecraft client = Minecraft.getInstance();
                                int originX = (client.player != null) ? client.player.getBlockX() : 0;
                                int originZ = (client.player != null) ? client.player.getBlockZ() : 0;

                                if (!LOCATE_RUNNING.compareAndSet(false, true)) {
                                    ctx.getSource().sendError(Component.literal("§c[SeedBase] Already searching for a structure. Wait for it to finish first."));
                                    return 0;
                                }
                                FabricClientCommandSource source = ctx.getSource();
                                source.sendFeedback(Component.literal("§7[SeedBase] Searching for the nearest " + type.getDisplayName() + "..."));
                                // Client commands run on the render thread; some searches take seconds to a minute (#46).
                                LOCATE_WORKER.execute(() -> {
                                    StructureLocation found = null;
                                    Throwable failure = null;
                                    try {
                                        found = StructureCalculator.findNearest(seed, type, originX, originZ, 8000);
                                    } catch (Throwable t) {
                                        failure = t;
                                    } finally {
                                        LOCATE_RUNNING.set(false);
                                    }
                                    StructureLocation loc = found;
                                    Throwable error = failure;
                                    client.execute(() -> reportLocate(client, source, seed, type, originX, originZ, loc, error));
                                });
                                return 1;
                            })
                        )
                    )
            );

            dispatcher.register(
                ClientCommands.literal("seedmap")
                    .executes(ctx -> {
                        Minecraft client = Minecraft.getInstance();
                        client.execute(() -> client.setScreenAndShow(new SeedMapScreen()));
                        return 1;
                    })
            );
        });
    }
}
