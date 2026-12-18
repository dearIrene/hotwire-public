package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.AddSupport;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.engine.InstanceFolder;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.fabric.screen.WebLinks;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.report.CrashedStarts;
import dev.moon.hotwire.store.SelfUpdate;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.pages.SettingsPage;
import dev.moon.hotwire.update.SwapAtClose;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateQueue;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CrashedStartsNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(CrashedStartsNotice.class);
    private static final long ASK_EVERY_MS = 200;

    private static final long WAIT_AT_MOST_MS = TimeUnit.MINUTES.toMillis(15);
    private static volatile boolean told;
    private static volatile ModrinthClient.@Nullable Version newer;
    private static final SelfUpdate CHECK = new SelfUpdate();

    private CrashedStartsNotice() {
    }

    static void begin() {
        LOGGER.warn("[Hotwire] Hotwire stays off in this start: the game crashed while starting with it");
        Thread.ofPlatform().name("hotwire-stand-back-update").daemon().start(() -> newer = CHECK.findNow());
        ClientLifecycleEvents.CLIENT_STARTED.register(CrashedStartsNotice::waitForMenu);
    }

    private static void waitForMenu(Minecraft started) {
        Thread.ofPlatform().name("hotwire-stand-back").daemon().start(() -> {
            long until = System.currentTimeMillis() + WAIT_AT_MOST_MS;
            while (!told && System.currentTimeMillis() < until) {
                if (CrashedStarts.getTold() != CrashedStarts.Told.NOTHING) {
                    started.execute(CrashedStartsNotice::showWhenReady);
                }
                try {
                    Thread.sleep(ASK_EVERY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
    }

    private static void showWhenReady() {
        Screen under = ModViews.openScreen();
        if (told || ModViews.openOverlay() != null || under == null) {
            return;
        }
        told = true;
        if (CrashedStarts.getTold() == CrashedStarts.Told.FOUND) {
            sendOnce();
        }
        Spellings.show(new ConfirmScreen(join -> {
            if (join) {
                WebLinks.open(SettingsPage.DISCORD);
            }
            offerAWayBack(under);
        }, Component.literal(Lang.get("hotwire.stand_back.title")),
                Component.literal(Lang.get("hotwire.stand_back.body")),
                Component.literal(Lang.get("hotwire.lost_hooks.join")),
                Component.literal(Lang.get("hotwire.lost_hooks.close"))));
    }

    private static void offerAWayBack(Screen under) {
        ModrinthClient.Version found = newer;
        if (found != null) {
            Spellings.show(new ConfirmScreen(update -> {
                if (update) {
                    queueUpdate(found);
                }
                Spellings.show(under);
            }, Component.literal(Lang.get("hotwire.stand_back.newer_title", found.number())),
                    Component.literal(Lang.get("hotwire.stand_back.newer_body")),
                    Component.literal(Lang.get("hotwire.stand_back.update")),
                    Component.literal(Lang.get("hotwire.lost_hooks.close"))));
            return;
        }
        Spellings.show(new ConfirmScreen(on -> {
            if (on) {
                CrashedStarts.turnBackOn(FabricLoader.getInstance().getGameDir().resolve("hotwire"));
            }
            Spellings.show(under);
        }, Component.literal(Lang.get("hotwire.stand_back.on_title")),
                Component.literal(Lang.get("hotwire.stand_back.on_body")),
                Component.literal(Lang.get("hotwire.stand_back.on")),
                Component.literal(Lang.get("hotwire.stand_back.keep_off"))));
    }

    private static void queueUpdate(ModrinthClient.Version version) {
        Thread.ofPlatform().name("hotwire-stand-back-update").daemon().start(() -> {
            try {
                FabricLoader loader = FabricLoader.getInstance();
                UpdateFolders folders = InstanceFolder.findUpdateFolders(ModsFolder.find(loader));
                UpdateQueue queue = new UpdateQueue(folders.queueFile());
                Path jar = CHECK.fetch(version);
                Path running = AddSupport.findFolderJar(folders.mods(), "hotwire");
                Path staged = UpdateQueue.putInStaging(folders.staging(), jar, false);
                String from = loader.getModContainer("hotwire")
                        .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
                queue.add(new UpdateQueue.Entry("hotwire", "Hotwire", from, version.number(),
                        running == null ? "" : String.valueOf(running.getFileName()),
                        running == null ? "" : FileHashes.findSha256(running), staged.toAbsolutePath().toString(),
                        FileHashes.findSha256(staged), "", System.currentTimeMillis()));
                Path swapper = EngineStart.findSwapperJar(folders);
                if (swapper != null) {
                    new SwapAtClose(queue, folders, swapper).arm();
                }
                LOGGER.info("[Hotwire] Hotwire {} goes in as the game closes", version.number());
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[Hotwire] could not fetch Hotwire {} to update to: {}", version.number(), e.toString());
            }
        });
    }

    private static void sendOnce() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            HotwireSettings settings = EarlyDefinitions.readSettings(loader);
            EngineStart.installTelemetry(loader, loader.getGameDir(), settings);
            LOGGER.error("[Hotwire] Hotwire stood back: the game crashed twice starting with it and started without"
                    + " it{}", CrashedStarts.isRetried() ? ", after the player turned it back on once" : "");
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] could not tell that Hotwire stood back: {}", e.toString());
        }
    }
}
