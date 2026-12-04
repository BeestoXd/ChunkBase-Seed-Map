package net.seedbase.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.seedbase.core.SeedManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    private static final Pattern SEED_PATTERN = Pattern.compile("Seed:\\s*\\[?(-?\\d+)\\]?", Pattern.CASE_INSENSITIVE);

    @Inject(method = "handleSystemChat", at = @At("HEAD"), cancellable = true)
    private void interceptSeedMessage(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        String content = packet.content().getString();
        if (content == null) return;

        // Check if server replied with the seed
        if (content.toLowerCase().contains("seed:")) {
            Matcher matcher = SEED_PATTERN.matcher(content);
            if (matcher.find()) {
                try {
                    long capturedSeed = Long.parseLong(matcher.group(1));
                    SeedManager.getInstance().setActiveSeed(capturedSeed, true);
                    SeedManager.getInstance().clearQueryPending();

                    Minecraft client = Minecraft.getInstance();
                    if (client.player != null) {
                        client.player.sendSystemMessage(
                                Component.literal("§a[SeedBase] Seed successfully detected from server: §e" + capturedSeed + " §a(saved for this server)")
                        );
                    }
                    ci.cancel();
                } catch (Exception ignored) {}
            }
        } else if (content.contains("Unknown or incomplete command") && content.contains("seed")) {
            // Server restricted /seed command! Suppress the ugly red error and guide the user
            SeedManager.getInstance().clearQueryPending();
            Minecraft client = Minecraft.getInstance();
            if (client.player != null) {
                client.player.sendSystemMessage(
                        Component.literal("§c[SeedBase] This server restricts the /seed command (No permission).")
                );
                client.player.sendSystemMessage(
                        Component.literal("§e[SeedBase] Please enter the seed manually with §b/seedbase seed <value>§e or click §bSet Seed§e in the Map GUI.")
                );
            }
            ci.cancel();
        } else if (SeedManager.getInstance().isQueryPending() && 
                  (content.toLowerCase().contains("permission") || content.toLowerCase().contains("unknown command"))) {
            SeedManager.getInstance().clearQueryPending();
            Minecraft client = Minecraft.getInstance();
            if (client.player != null) {
                client.player.sendSystemMessage(
                        Component.literal("§c[SeedBase] This server restricts the /seed command (No permission).")
                );
                client.player.sendSystemMessage(
                        Component.literal("§e[SeedBase] Please enter the seed manually with §b/seedbase seed <value>§e or click §bSet Seed§e in the Map GUI.")
                );
            }
            ci.cancel();
        }
    }
}
