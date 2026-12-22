package dev.moon.hotwire.fabric;

import dev.moon.hotwire.engine.CrashGuard;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notices;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.server.packs.repository.PackRepository;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PackChoices {
    private static final Logger LOGGER = LoggerFactory.getLogger(PackChoices.class);
    private static volatile @Nullable List<String> chosen;
    private static volatile @Nullable List<String> incompatible;

    private static volatile Set<String> failed = Set.of();

    private static volatile WeakReference<Throwable> told = new WeakReference<>(null);

    private PackChoices() {
    }

    public static void note(Options options, Throwable cause) {
        ActionJournal journal = ActionJournal.get();
        if (!journal.isChangeUnderWay() && journal.getLastChange().isEmpty()) {
            chosen = null;
            return;
        }
        tellFailed(cause, () -> LOGGER.warn("[Hotwire] a resource reload failed after a mod change; the game turns the"
                + " packs off for this session", cause));
        chosen = List.copyOf(options.resourcePacks);
        incompatible = List.copyOf(options.incompatibleResourcePacks);
    }

    static void tellFailed(Throwable cause, Runnable tell) {
        List<String> shaders = CoreShaderPacks.findBehind(cause);
        if (!shaders.isEmpty()) {
            LOGGER.info("[Hotwire] the shaders that could not be made are of the player's own packs {}", shaders);
        }
        Throwable innermost = Causes.findInnermost(cause);
        boolean sent = innermost.equals(told.get());
        told = new WeakReference<>(innermost);
        if (sent || !shaders.isEmpty() || Causes.isRefusedByGame(cause)
                || CrashGuard.isUnsent(GameReports.describeTrace(cause).value(), cause)) {
            Telemetry.runUnsent(tell);
        } else {
            tell.run();
        }
    }

    public static boolean putBack(Options options) {
        List<String> packs = chosen;
        List<String> allowed = incompatible;
        chosen = null;
        incompatible = null;
        if (packs == null || allowed == null) {
            return false;
        }
        options.resourcePacks.clear();
        options.resourcePacks.addAll(packs);
        options.incompatibleResourcePacks.clear();
        options.incompatibleResourcePacks.addAll(allowed);
        failed = Set.copyOf(packs);
        LOGGER.info("[Hotwire] the player's choice of {} packs stays in options.txt", packs.size());
        if (!packs.isEmpty()) {
            Notices.show("Hotwire", Lang.get("hotwire.reload.packs_kept"));
        }
        return true;
    }

    private static volatile boolean reselecting;

    public static Set<String> getFailed() {
        return failed;
    }

    public static void runReselecting(Runnable reload) {
        reselecting = true;
        try {
            reload.run();
        } finally {
            reselecting = false;
        }
    }

    public static void selectChosen(PackRepository repository) {
        Minecraft game = Minecraft.getInstance();
        if (!reselecting || game.options == null || !repository.equals(game.getResourcePackRepository())) {
            return;
        }
        Collection<String> selected = repository.getSelectedIds();
        List<String> back = game.options.resourcePacks.stream()
                .filter(id -> repository.isAvailable(id) && !selected.contains(id) && !failed.contains(id)).toList();
        if (back.isEmpty()) {
            return;
        }
        Set<String> wanted = new LinkedHashSet<>();
        selected.stream().filter(id -> !game.options.resourcePacks.contains(id)).forEach(wanted::add);
        game.options.resourcePacks.stream().filter(id -> repository.isAvailable(id) && !failed.contains(id))
                .forEach(wanted::add);
        repository.setSelected(wanted);
        LOGGER.info("[Hotwire] the packs the player chose are on again: {}", back);
    }
}
