package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.InstanceFolder;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.fabric.screen.CrashPopup;
import dev.moon.hotwire.report.StartWatch;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.update.StartChanges;
import dev.moon.hotwire.update.SwapAtClose;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class StartRevert {
    private static final Logger LOGGER = LoggerFactory.getLogger(StartRevert.class);

    private StartRevert() {
    }

    static void listen() {
        StartWatch.listen(StartRevert::offer, StartRevert::confirm);
    }

    private static UpdateFolders findFolders() {
        return InstanceFolder.findUpdateFolders(ModsFolder.find(FabricLoader.getInstance()));
    }

    private static void confirm() {
        try {
            new UpdateQueue(findFolders().queueFile()).confirmApplied();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the jars put in before this start could not be marked as started with", e);
        }
    }

    private static boolean offer(String why, String evidence, boolean closing) {
        UpdateFolders folders = findFolders();
        UpdateQueue queue = new UpdateQueue(folders.queueFile());
        StartChanges.Offer offer = StartChanges.find(queue, folders.mods(), folders.replaced(), evidence);
        if (offer == null) {
            return false;
        }
        LOGGER.error("[Hotwire] {}. Put in by Hotwire since the last start that reached the menu and suspected: {}",
                why, offer.suspected().stream().map(one -> one.modId() + " " + one.toVersion()).toList());
        String title = Lang.get("hotwire.start_revert.title");
        String yes = Lang.get(offer.back().size() == 1 ? "hotwire.start_revert.yes" : "hotwire.start_revert.yes_all");
        String said = StartChanges.describe(offer);

        boolean back = Flags.ONECLIENT ? "yes".equals(Flags.START_REVERT)
                : CrashPopup.show(title, said, yes, Lang.get("hotwire.start_revert.no"), yes + "?");
        String asked = title + " | " + said.replace('\n', ' ') + " | answered " + (back ? yes
                : Lang.get("hotwire.start_revert.no"));
        LOGGER.info("[Hotwire] asked: {}", asked);
        if (Flags.ONECLIENT) {
            try {
                Files.writeString(folders.queueFile().resolveSibling("start-revert-asked.txt"), asked);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] the asked words could not be kept for the test", e);
            }
        }
        if (!back) {
            return true;
        }
        Path hotwire = findOwnJar(folders);
        try {
            queue.queueReverts(offer.back());
            if (hotwire == null) {
                throw new IOException("Hotwire's own jar was not found to run the swapper from");
            }
            new SwapAtClose(queue, folders, hotwire).startForReverts();
            LOGGER.info("[Hotwire] {} go back out of the mods folder once the game's process has ended",
                    offer.back().stream().map(UpdateQueue.AppliedJar::file).toList());
            if (Flags.ONECLIENT) {
                return true;
            }
            CrashPopup.show(title, Lang.get(closing ? "hotwire.start_revert.done" : "hotwire.start_revert.done_close",
                    folders.removedJars()), Lang.get("hotwire.start_revert.ok"),
                    Lang.get("hotwire.start_revert.ok"), "");
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Hotwire] the jars could not be queued to go back out", e);
            CrashPopup.show(title, Lang.get("hotwire.start_revert.failed", offer.back().stream()
                    .map(UpdateQueue.AppliedJar::file).toList(), folders.mods()), Lang.get("hotwire.start_revert.ok"),
                    Lang.get("hotwire.start_revert.ok"), "");
        }
        return true;
    }

    private static @Nullable Path findOwnJar(UpdateFolders folders) {
        try {
            return EngineStart.findSwapperJar(folders);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }
}
