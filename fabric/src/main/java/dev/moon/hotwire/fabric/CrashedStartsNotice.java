package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.AddSupport;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.engine.InstanceFolder;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.fabric.screen.WebLinks;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.report.CrashedStarts;
import dev.moon.hotwire.report.StartWatch;
import dev.moon.hotwire.store.SelfUpdate;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.pages.SettingsPage;
import dev.moon.hotwire.update.SwapAtClose;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CrashedStartsNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(CrashedStartsNotice.class);
    private static final long ASK_EVERY_MS = 1_000;

    private static final long CHECK_AT_MOST_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static volatile boolean told;
    private static volatile boolean checked;
    private static final long BEGAN = System.nanoTime();
    private static volatile ModrinthClient.@Nullable Version newer;
    private static final SelfUpdate CHECK = new SelfUpdate();

    private static volatile String answers = Flags.STAND_BACK_ANSWERS;

    private CrashedStartsNotice() {
    }

    static void begin() {
        LOGGER.warn("[Hotwire] Hotwire stays off in this start: the game crashed while starting with it");
        Thread.ofPlatform().name("hotwire-stand-back-update").daemon().start(() -> {
            try {
                newer = CHECK.findNow();
            } finally {
                checked = true;
            }
        });
        ClientLifecycleEvents.CLIENT_STARTED.register(CrashedStartsNotice::waitForMenu);
    }

    private static void waitForMenu(Minecraft started) {
        Thread.ofPlatform().name("hotwire-stand-back").daemon().start(() -> {
            while (!told) {
                if (CrashedStarts.getTold() == CrashedStarts.Told.NOTHING && StartLoadCheck.isLoaded()) {
                    StartWatch.reachMenu();
                    if (CrashedStarts.getTold() == CrashedStarts.Told.NOTHING) {
                        return;
                    }
                }
                if (CrashedStarts.getTold() != CrashedStarts.Told.NOTHING
                        && (checked || System.nanoTime() - BEGAN > CHECK_AT_MOST_NANOS)) {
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
        if (told || ModViews.openOverlay() != null || under == null || !isAtMenu(under)) {
            return;
        }
        told = true;
        if (CrashedStarts.getTold() == CrashedStarts.Told.FOUND) {
            sendOnce();
        }
        ask(join -> {
            if (join) {
                WebLinks.open(SettingsPage.DISCORD);
            }
            offerAWayBack(under);
        }, Lang.get("hotwire.stand_back.title"), Lang.get("hotwire.stand_back.body") + findReport(),
                Lang.get("hotwire.lost_hooks.join"), Lang.get("hotwire.lost_hooks.close"));
    }

    private static void ask(Consumer<Boolean> answered, String title, String body, String yes, String no) {
        String next = takeAnswer();
        if (!next.isEmpty()) {
            LOGGER.info("[Hotwire] stand-back test answers {} to: {}", next, title);
            answered.accept(next.equals("yes"));
            return;
        }
        Spellings.show(new ConfirmScreen(answered::accept, Component.literal(title), Component.literal(body),
                Component.literal(yes), Component.literal(no)));
    }

    private static boolean isAtMenu(Screen under) {
        Minecraft game = Minecraft.getInstance();
        return game.level == null && game.getConnection() == null && game.getSingleplayerServer() == null
                && !(under instanceof ConnectScreen);
    }

    private static void offerAWayBack(Screen under) {
        ModrinthClient.Version found = newer;
        Path testJar = Flags.STAND_BACK_UPDATE_JAR.isEmpty() ? null : Path.of(Flags.STAND_BACK_UPDATE_JAR);
        if (found != null || testJar != null) {
            String number = found != null ? found.number() : "test";
            ask(update -> {
                if (update) {
                    queueUpdate(found, testJar, number);
                    Spellings.show(under);
                } else {
                    offerToTurnBackOn(under, "");
                }
            }, Lang.get("hotwire.stand_back.newer_title", number), Lang.get("hotwire.stand_back.newer_body"),
                    Lang.get("hotwire.stand_back.update"), Lang.get("hotwire.lost_hooks.close"));
            return;
        }
        offerToTurnBackOn(under, "");
    }

    private static void offerToTurnBackOn(Screen under, String failed) {
        ask(on -> {
            if (on) {
                CrashedStarts.turnBackOn();
            }
            Spellings.show(under);
            closeIfTestAsks();
        }, Lang.get("hotwire.stand_back.on_title"), failed + Lang.get("hotwire.stand_back.on_body"),
                Lang.get("hotwire.stand_back.on"), Lang.get("hotwire.stand_back.keep_off"));
    }

    private static String takeAnswer() {
        int comma = answers.indexOf(',');
        String next = comma < 0 ? answers : answers.substring(0, comma);
        answers = comma < 0 ? "" : answers.substring(comma + 1);
        return next.strip();
    }

    private static void closeIfTestAsks() {
        if (answers.startsWith("close")) {
            takeAnswer();
            Minecraft.getInstance().execute(() -> Minecraft.getInstance().stop());
        }
    }

    private static void queueUpdate(ModrinthClient.@Nullable Version version, @Nullable Path testJar, String number) {
        Thread.ofPlatform().name("hotwire-stand-back-update").daemon().start(() -> {
            try {
                FabricLoader loader = FabricLoader.getInstance();
                UpdateFolders folders = InstanceFolder.findUpdateFolders(ModsFolder.find(loader));
                UpdateQueue queue = new UpdateQueue(folders.queueFile());
                Path jar = version != null ? CHECK.fetch(version) : Objects.requireNonNull(testJar);
                Path running = AddSupport.findFolderJar(folders.mods(), "hotwire");
                Path staged = UpdateQueue.putInStaging(folders.staging(), jar, false);
                String from = loader.getModContainer("hotwire")
                        .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
                queue.add(new UpdateQueue.Entry("hotwire", "Hotwire", from, number,
                        running == null ? "" : String.valueOf(running.getFileName()),
                        running == null ? "" : FileHashes.findSha256(running), staged.toAbsolutePath().toString(),
                        FileHashes.findSha256(staged), "", System.currentTimeMillis()));
                Path swapper = EngineStart.findSwapperJar(folders);
                if (swapper != null) {
                    new SwapAtClose(queue, folders, swapper).arm();
                }
                LOGGER.info("[Hotwire] Hotwire {} goes in as the game closes", number);
                closeIfTestAsks();
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[Hotwire] could not fetch Hotwire {} to update to: {}", number, e.toString());
                String why = e.getMessage() == null ? e.toString() : e.getMessage();

                Minecraft.getInstance().execute(() -> {
                    Screen now = Spellings.openScreen();
                    if (now != null && isAtMenu(now)) {
                        offerToTurnBackOn(now, Lang.get("hotwire.stand_back.update_failed", why) + "\n\n");
                    }
                });
            }
        });
    }

    private static String findReport() {
        Path reports = FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("reports");
        try (Stream<Path> all = Files.list(reports)) {
            return all.filter(file -> file.getFileName().toString().startsWith("Hotwire start report"))
                    .max(Comparator.comparing(file -> file.getFileName().toString()))
                    .map(file -> "\n\n" + Lang.get("hotwire.stand_back.report", file.getFileName())).orElse("");
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    private static void sendOnce() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            HotwireSettings settings = EarlyDefinitions.readSettings(loader);

            EngineStart.installTelemetry(loader, loader.getGameDir(), settings, false);
            String pattern = "[Hotwire] Hotwire stood back: the game crashed twice starting with it and started"
                    + " without it{}; the last crash: {}; its causes from the deepest up: {}; at {}";
            List<Object> crash = CrashedStarts.describeCrash();
            Object[] values = {CrashedStarts.isRetried() ? ", after the player turned it back on once" : "",
                crash.get(0), crash.get(1), crash.get(2)};
            LOGGER.warn(pattern, values);
            Telemetry.note(CrashedStartsNotice.class.getName(), "ERROR", pattern, values, null);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] could not tell that Hotwire stood back: {}", e.toString());
        }
    }
}
