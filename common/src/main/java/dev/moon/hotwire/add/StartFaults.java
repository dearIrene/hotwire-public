package dev.moon.hotwire.add;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class StartFaults {
    private static final String NOT_STARTED = "Could not initialize class ";

    private static volatile Predicate<String> changed = type -> true;

    private StartFaults() {
    }

    public static boolean isFailingAtLaunchToo(Throwable thrown, ClassLoader loader) {
        return MissingMember.isFailingAtLaunchToo(thrown, loader, changed);
    }

    public static void readWidenedWith(Predicate<String> isWidened) {
        MissingMember.readWidenedWith(isWidened);
    }

    public static void readChangedWith(Predicate<String> isChanged) {
        changed = isChanged;
    }

    public static @Nullable String findThrower(Throwable thrown, Set<String> mods,
            Function<String, @Nullable String> modOfClass, Function<String, @Nullable String> modOfHandler) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable at = thrown; at != null && seen.add(at); at = at.getCause()) {
            String message = at instanceof NoClassDefFoundError ? at.getMessage() : null;
            if (message != null && message.startsWith(NOT_STARTED)) {
                String mod = modOfClass.apply(message.substring(NOT_STARTED.length()).trim());
                if (mod != null && mods.contains(mod)) {
                    return mod;
                }
            }
            for (StackTraceElement frame : at.getStackTrace()) {
                String mod = modOfClass.apply(frame.getClassName());
                if (mod == null) {
                    mod = modOfHandler.apply(frame.getMethodName());
                }
                if (mod != null && mods.contains(mod)) {
                    return mod;
                }
            }
        }
        return null;
    }
}
