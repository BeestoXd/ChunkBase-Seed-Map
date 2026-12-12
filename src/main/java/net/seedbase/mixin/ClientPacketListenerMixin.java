package net.seedbase.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.seedbase.client.SeedReplyParser;
import net.seedbase.core.SeedManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {

    @Inject(method = "handleSystemChat", at = @At("HEAD"), cancellable = true)
    private void interceptSeedMessage(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        Component message = packet.content();
        if (message == null) return;
        String content = message.getString();

        // The reply is matched on its translation key, so it works in every client language.
        Long capturedSeed = SeedReplyParser.findSeed(message);
        if (capturedSeed != null) {
            SeedManager.getInstance().setActiveSeed(capturedSeed, true);
            SeedManager.getInstance().clearQueryPending();

            Minecraft client = Minecraft.getInstance();
            if (client != null && client.player != null) {
                client.player.sendSystemMessage(
                        Component.literal("§a[SeedBase] Seed successfully detected from server: §e" + capturedSeed + " §a(saved for this server)")
                );
            }
            ci.cancel();
        } else if (SeedReplyParser.isSeedCommandRejected(message)) {
            // Server restricted /seed command! Suppress the ugly red error and guide the user
            SeedManager.getInstance().clearQueryPending();
            Minecraft client = Minecraft.getInstance();
            if (client != null && client.player != null) {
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
