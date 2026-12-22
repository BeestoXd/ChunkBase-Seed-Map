package net.seedbase.client;

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.seedbase.core.ServerRules;
import net.seedbase.gui.SeedMapScreen;
import net.seedbase.waypoint.WaypointManager;

import java.util.Set;
import java.util.stream.Collectors;

/** Listens for the codes a server turns features off with, and tells the player what changed. */
final class ServerRulesListener {
    private ServerRulesListener() {}

    static void register() {
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> {
            String text = message.getString();
            Set<ServerRules.Feature> before = ServerRules.turnedOff();
            if (!ServerRules.read(text)) return true;
            if (!ServerRules.turnedOff().equals(before)) announce();
            // A message that only carries codes would show as an empty line.
            return !text.replaceAll("(?s)§.", "").isBlank();
        });
    }

    private static void announce() {
        if (!ServerRules.allows(ServerRules.Feature.SEED_MAP)) {
            WaypointManager.Waypoint waypoint = WaypointManager.getInstance().getActiveWaypoint();
            if (waypoint != null && !waypoint.isMarker()) WaypointManager.getInstance().clearWaypoint();
            SeedMapScreen.clearSessionCache();
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return;
        Set<ServerRules.Feature> off = ServerRules.turnedOff();
        client.player.sendSystemMessage(Component.literal(off.isEmpty()
                ? "§6[SeedBase] §fThis server allows every map feature again."
                : "§6[SeedBase] §fThis server has turned off: §e"
                        + off.stream().map(ServerRules.Feature::label).collect(Collectors.joining(", ")) + "§f."));
    }
}
