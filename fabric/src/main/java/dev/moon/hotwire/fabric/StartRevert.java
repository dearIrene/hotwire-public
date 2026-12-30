package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.DisabledJars;
import dev.moon.hotwire.engine.InstanceFolder;
import dev.moon.hotwire.engine.LastingMods;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.fabric.screen.CrashPopup;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.report.StartCause;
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

    private static final long WAIT_MILLIS = 5 * 60_000;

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

        if (offerOn(folders, closing)) {
            return true;
        }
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
        boolean back = ask(folders, title, said, yes, closing);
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
            tell(title, Lang.get(closing ? "hotwire.start_revert.done" : "hotwire.start_revert.done_close",
                    folders.removedJars()), closing);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Hotwire] the jars could not be queued to go back out", e);
            tell(title, Lang.get("hotwire.start_revert.failed", offer.back().stream()
                    .map(UpdateQueue.AppliedJar::file).toList(), folders.mods()), closing);
        }
        return true;
    }

    private static boolean ask(UpdateFolders folders, String title, String said, String yes, boolean closing) {
        String no = Lang.get("hotwire.start_revert.no");
        boolean answer = Flags.ONECLIENT ? "yes".equals(Flags.START_REVERT)
                : show(title, said, yes, no, yes + "?", closing);
        String asked = title + " | " + said.replace('\n', ' ') + " | answered " + (answer ? yes : no);
        LOGGER.info("[Hotwire] asked: {}", asked);
        if (Flags.ONECLIENT) {
            try {
                Files.writeString(folders.queueFile().resolveSibling("start-revert-asked.txt"), asked);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] the asked words could not be kept for the test", e);
            }
        }
        return answer;
    }

    private static void tell(String title, String said, boolean closing) {
        String ok = Lang.get("hotwire.start_revert.ok");
        show(title, said, ok, ok, "", closing);
    }

    private static boolean show(String title, String said, String yes, String no, String question, boolean closing) {
        return CrashPopup.showOnItsOwnThread(title, said, yes, no, question, closing ? WAIT_MILLIS : 0);
    }

    private static boolean offerOn(UpdateFolders folders, boolean closing) {
        Path mods = folders.mods();
        StartCause cause = StartWatch.findWant();
        if (cause == null) {
            return false;
        }
        String missing = cause.findMissingClass();
        Path off = missing == null ? null : StartChanges.findNamedOff(mods, missing,
                FabricLoader.getInstance()::isModLoaded, ModPolicy::isNewer);
        ModManifest manifest = off == null ? null : JarLookup.findManifest(off);
        if (off == null || manifest == null) {
            return false;
        }
        String needing = cause.findMod();
        String title = Lang.get("hotwire.start_revert.title");
        String yes = Lang.get("hotwire.start_revert.yes_on");
        String said = needing == null ? Lang.get("hotwire.start_revert.needs_off", manifest.name())
                : Lang.get("hotwire.start_revert.named_needs_off", findName(needing), manifest.name());
        boolean on = ask(folders, title, said, yes, closing);
        LOGGER.info("[Hotwire] the start died for want of {}, which is in {}: named on again: {}", missing,
                off.getFileName(), on);
        if (on) {
            try {
                LastingMods.open(mods);
                DisabledJars.rename(off);
                LastingMods.sync();
            } catch (IOException | RuntimeException e) {
                LOGGER.error("[Hotwire] {} could not be named on again", off.getFileName(), e);
                tell(title, Lang.get("hotwire.start_revert.on_failed", off.getFileName(), mods), closing);
            }
        }
        return true;
    }

    private static String findName(String id) {
        return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getName()).orElse(id);
    }

    private static @Nullable Path findOwnJar(UpdateFolders folders) {
        try {
            return EngineStart.findSwapperJar(folders);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }
}
