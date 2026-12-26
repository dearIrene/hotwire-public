package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.ui.Lang;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class UnsupportedNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnsupportedNotice.class);

    private static final long ASK_EVERY_MS = 500;
    private static volatile boolean shown;

    private UnsupportedNotice() {
    }

    private static String findBridge() {
        if (LaunchSupport.isLunar()) {
            return "Lunar Client";
        }
        return FabricLoader.getInstance().isModLoaded("connector") ? "Sinytra Connector" : "a loader bridge";
    }

    static void tellAtTitle() {
        LOGGER.warn("[Hotwire] Hotwire stays off: it only works on Fabric Loader itself, and this game loads Fabric"
                + " mods through {}", findBridge());
        Path read = FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("unsupported-read");
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            if (Files.exists(read)) {
                Spellings.addSystemToast(client, getTitle(), getBody());
            } else {
                Thread.ofPlatform().name("hotwire-unsupported").daemon().start(() -> waitForMenu(client, read));
            }
        });
    }

    static Screen makeScreen(Screen parent, Runnable onOk) {
        return new AlertScreen(() -> {
            Spellings.show(parent);
            onOk.run();
        }, getTitle(), getBody());
    }

    private static Component getTitle() {
        return Component.literal(Lang.get("hotwire.unsupported.title"));
    }

    private static Component getBody() {
        return Component.literal(LaunchSupport.isLunar() ? Lang.get("hotwire.switch.lunar")
                : Lang.get("hotwire.unsupported.body", findBridge()));
    }

    private static void waitForMenu(Minecraft client, Path read) {
        while (!shown) {
            client.execute(() -> showWhenReady(client, read));
            try {
                Thread.sleep(ASK_EVERY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void showWhenReady(Minecraft client, Path read) {
        Screen under = ModViews.openScreen();
        if (shown || under == null || ModViews.openOverlay() != null || client.level != null) {
            return;
        }
        shown = true;
        Spellings.show(makeScreen(under, () -> {
            try {
                Files.createDirectories(read.getParent());
                Files.writeString(read, "");
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] could not note that this was read; it is shown again: {}", e.toString());
            }
        }));
    }
}
