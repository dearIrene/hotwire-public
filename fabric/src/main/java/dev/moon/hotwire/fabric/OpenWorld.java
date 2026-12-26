package dev.moon.hotwire.fabric;

import net.minecraft.client.Minecraft;

public final class OpenWorld {
    private static volatile boolean atEdge;

    private OpenWorld() {
    }

    public static void note(Minecraft game) {
        atEdge = game.level != null;
    }

    public static boolean isOpen() {
        return atEdge && Minecraft.getInstance().level != null;
    }
}
