package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notices;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OffModSaves {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffModSaves.class);

    private static volatile @Nullable OffModSaves installed;

    private static volatile @Nullable String foundLast;
    private final Function<String, String> nameOf;

    private final Map<String, Object> told = new ConcurrentHashMap<>();

    private OffModSaves(Function<String, String> nameOf) {
        this.nameOf = nameOf;
    }

    public static void install(Function<String, String> nameOf) {
        installed = new OffModSaves(nameOf);
    }

    public static boolean isIdle() {
        return !Tripwire.isAnyWatched();
    }

    public static <T> T run(Supplier<T> step) {
        if (!Tripwire.isAnyWatched()) {
            return step.get();
        }

        if (Tripwire.markHotwireWork(true)) {
            return step.get();
        }

        Set<String> threw = new HashSet<>();
        Throwable unowned;
        while (true) {
            try {
                return runGated(step, Set.copyOf(threw));
            } catch (RuntimeException | LinkageError e) {
                String mod = onFailed(e);
                if (mod == null || !threw.add(mod)) {
                    unowned = e;
                    break;
                }
            }
        }

        String last = foundLast;
        if (last != null && Tripwire.isWatched(last) && threw.add(last)) {
            try {
                return runGated(step, Set.copyOf(threw));
            } catch (RuntimeException | LinkageError e) {
                threw.remove(last);
            }
        }

        T closed = step.get();
        tellUnowned(unowned);
        boolean whole = true;

        for (String mod : Tripwire.findWatched()) {
            if (!mod.equals(last) && threw.add(mod)) {
                try {
                    T found = runGated(step, Set.copyOf(threw));
                    foundLast = mod;
                    return found;
                } catch (RuntimeException | LinkageError e) {
                    LOGGER.debug("[Hotwire] the save ran again with {} gated and threw: {}", threw, e.toString());
                    threw.remove(mod);
                    whole = false;
                }
            }
        }

        return whole ? closed : step.get();
    }

    private static <T> T runGated(Supplier<T> step, Set<String> gated) {
        Tripwire.markHotwireWork(true);
        Set<String> before = Tripwire.setGatedInWork(gated);
        try {
            return step.get();
        } finally {
            Tripwire.setGatedInWork(before);
            Tripwire.markHotwireWork(false);
        }
    }

    private static @Nullable String onFailed(Throwable thrown) {
        String mod = findOffMod(thrown);
        OffModSaves saves = installed;
        if (mod == null || (saves != null && !saves.isFirstFor(mod))) {
            return mod;
        }
        LOGGER.warn("[Hotwire] {} is off and its code threw in a save or load; it runs again with {}'s gates closed,"
                + " so what it holds is saved as it reads while off", mod, mod, thrown);
        if (saves != null) {
            Notices.show(Lang.get("hotwire.off_save.title"), Lang.get("hotwire.off_save.failed",
                    saves.nameOf.apply(mod)));
        }
        return mod;
    }

    private static void tellUnowned(Throwable thrown) {
        OffModSaves saves = installed;
        if (saves == null || saves.isFirstFor(null)) {
            LOGGER.warn("[Hotwire] a save or load threw with the code of off mods let in, none of them in its frames;"
                    + " it ran again with their gates closed", thrown);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private boolean isFirstFor(@Nullable String mod) {
        Object watch = mod == null ? null : Tripwire.findWatch(mod);
        Object now = watch == null ? this : watch;
        return this.told.put(mod == null ? "" : mod, now) != now;
    }

    static @Nullable String findOffMod(Throwable thrown) {
        for (Throwable at : Causes.list(thrown).reversed()) {
            for (StackTraceElement frame : at.getStackTrace()) {
                String mod = TripwireSites.findModOfClass(frame.getClassName().replace('.', '/'));
                if (mod != null && Tripwire.isWatched(mod)) {
                    return mod;
                }
            }
        }
        return null;
    }
}
