package dev.moon.hotwire.fabric;

import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.engine.JvmParts;
import dev.moon.hotwire.seam.Games;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;

final class InWorldWork {
    private static final Duration LOOK_DELAY = Duration.ofSeconds(20);

    private static final Duration FILL_DELAY = Duration.ofSeconds(60);

    private InWorldWork() {
    }

    static void onJoined(HotwireEngine engine) {
        JvmParts parts = engine.findParts();
        if (parts == null) {
            return;
        }
        int world = parts.runner().getWorldsOpened();
        lookAheadSoon(parts, world);
        fillCacheSoon(engine, parts, world);
    }

    private static boolean isStill(JvmParts parts, int world) {
        return parts.runner().getWorldsOpened() == world && Minecraft.getInstance().level != null;
    }

    private static void lookAheadSoon(JvmParts parts, int world) {
        CompletableFuture.delayedExecutor(LOOK_DELAY.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            Runnable look = () -> {
                if (isStill(parts, world)) {
                    parts.runner().lookAheadForAll();
                }
            };
            if (AheadWork.isLookEarly()) {
                if (!Games.getNow().isPlaying()) {
                    look.run();
                }
            } else {
                AheadWork.runWhenAsked("look in a world", look);
            }

            AheadWork.runWhenAsked("statics in a world", () -> {
                if (isStill(parts, world)) {
                    parts.runner().preloadStatics(parts.instrumentation());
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
