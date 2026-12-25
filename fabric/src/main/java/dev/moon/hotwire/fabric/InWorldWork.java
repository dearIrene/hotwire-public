package dev.moon.hotwire.fabric;

import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.engine.JvmParts;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;

final class InWorldWork {
    private static final Duration READ_DELAY = Duration.ofSeconds(20);

    private static final Duration FILL_DELAY = Duration.ofSeconds(60);

    private InWorldWork() {
    }

    static void onJoined(HotwireEngine engine) {
        JvmParts parts = engine.findParts();
        if (parts == null) {
            return;
        }
        int world = parts.runner().getWorldsOpened();
        readAheadSoon(parts, world);
        fillCacheSoon(engine, parts, world);
    }

    private static boolean isStill(JvmParts parts, int world) {
        return parts.runner().getWorldsOpened() == world && Minecraft.getInstance().level != null;
    }

    private static void readAheadSoon(JvmParts parts, int world) {
        CompletableFuture.delayedExecutor(READ_DELAY.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            AheadWork.runWhenAsked("classes in a world", () -> {
                if (isStill(parts, world)) {
                    parts.runner().readAheadForAll();
                }
            });
        });
    }

    private static void fillCacheSoon(HotwireEngine engine, JvmParts parts, int world) {
        if (!engine.getSettings().isAutoFillOn()) {
            return;
        }
        CompletableFuture.delayedExecutor(FILL_DELAY.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            AheadWork.runWhenAsked("switch cache in a world", () -> {
                if (isStill(parts, world)) {
                    parts.runner().getSwitcher().getFiller().fillLoadedSince();
                }
            });
        });
    }
}
