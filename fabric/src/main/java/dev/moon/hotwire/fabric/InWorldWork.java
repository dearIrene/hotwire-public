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

    static void lookAheadSoon(HotwireEngine engine) {
        CompletableFuture.delayedExecutor(LOOK_DELAY.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            JvmParts parts = engine.findParts();
            if (parts == null) {
                return;
            }
            Runnable look = () -> {
                if (Minecraft.getInstance().level != null) {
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
                if (Minecraft.getInstance().level != null) {
                    parts.runner().preloadStatics(parts.instrumentation());
                }
            });
        });
    }

    static void fillCacheSoon(HotwireEngine engine) {
        if (!engine.getSettings().isAutoFillOn()) {
            return;
        }
        CompletableFuture.delayedExecutor(FILL_DELAY.toSeconds(), TimeUnit.SECONDS).execute(() -> {
            JvmParts parts = engine.findParts();
            AheadWork.runWhenAsked("switch cache in a world", () -> {
                if (parts != null && Minecraft.getInstance().level != null) {
                    parts.runner().getSwitcher().getFiller().fillLoadedSince();
                }
            });
        });
    }
}
