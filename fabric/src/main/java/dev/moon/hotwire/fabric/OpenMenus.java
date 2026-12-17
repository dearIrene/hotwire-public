package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.telemetry.Telemetry;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OpenMenus {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenMenus.class);

    private OpenMenus() {
    }

    public static void log() {
        try {
            Minecraft client = Minecraft.getInstance();
            Player player = client.player;
            MinecraftServer server = GameClasses.findServer(client);
            ServerPlayer served = player == null || server == null ? null
                    : server.getPlayerList().getPlayer(player.getUUID());
            LOGGER.info("[Hotwire] the menus open as a slot past the end met the client: client {}, server {}",
                    new Telemetry.Plain(describe(player)), new Telemetry.Plain(describe(served)));
        } catch (RuntimeException e) {
            LOGGER.debug("[Hotwire] the open menus could not be read: {}", e.toString());
        }
    }

    private static String describe(@Nullable Player player) {
        if (player == null) {
            return "none";
        }
        AbstractContainerMenu menu = player.containerMenu;
        return menu.getClass().getName() + " " + menu.containerId + " with " + menu.slots.size() + " slots";
    }
}
