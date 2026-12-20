package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.report.CrashSection;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinErrorHandler;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class LostHooks implements IMixinErrorHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(LostHooks.class);
    private static final String OWN = "dev.moon.hotwire.fabric.mixin.";
    private static final int MOST_SAID = 300;

    private static volatile @Nullable String lost;

    private static volatile @Nullable Runnable onLost;

    private static volatile String halfMade = "";

    private static volatile String failed = "";

    private static volatile String lastMod = "";
    private static volatile long lastAt;

    public LostHooks() {
    }

    static void listen() {
        Mixins.registerErrorHandlerClass(LostHooks.class.getName());
        CrashSection.findHalfMadeWith(LostHooks::findHalfMade);

        if (Flags.LOST_HOOK != null) {
            note(Flags.LOST_HOOK);
        }
    }

    static @Nullable String findLost() {
        return lost;
    }

    static void setOnLost(Runnable then) {
        onLost = then;
    }

    @Override
    public @Nullable ErrorAction onPrepareError(IMixinConfig config, Throwable failure, IMixinInfo mixin,
            ErrorAction action) {
        note(mixin, failure);
        return null;
    }

    @Override
    public @Nullable ErrorAction onApplyError(String targetClassName, Throwable failure, IMixinInfo mixin,
            ErrorAction action) {
        note(mixin, failure);
        if (!mixin.getClassName().startsWith(OWN)) {
            String said = String.valueOf(failure.getMessage());
            int end = said.indexOf('\n');
            said = end < 0 ? said : said.substring(0, end);
            Object mod = mixin.getConfig().hasDecoration(FabricUtil.KEY_MOD_ID)
                    ? mixin.getConfig().getDecoration(FabricUtil.KEY_MOD_ID) : mixin.getConfig().getName();
            String line = targetClassName.replace('.', '/') + " " + mixin.getName() + " of " + mod
                    + " could not be put in (" + (said.length() > MOST_SAID ? said.substring(0, MOST_SAID) : said)
                    + ")";
            lastMod = String.valueOf(mod);
            lastAt = System.nanoTime();
            synchronized (LostHooks.class) {
                if (action == ErrorAction.ERROR) {
                    failed = line;
                } else {
                    halfMade = halfMade + line + "\n";
                }
            }
        }
        return null;
    }

    static @Nullable String findHalfMade(String internal) {
        String prefix = internal + " ";
        for (String line : halfMade.lines().toList()) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length());
            }
        }
        return null;
    }

    static String findModOfLast(long within) {
        return lastAt != 0 && System.nanoTime() - lastAt <= within ? lastMod : "";
    }

    static String findFailed() {
        return failed;
    }

    private static void note(IMixinInfo mixin, Throwable failure) {
        if (!mixin.getClassName().startsWith(OWN)) {
            return;
        }
        note(mixin.getName() + ": " + failure.getMessage());
    }

    private static void note(String line) {
        LOGGER.warn("[Hotwire] a hook could not be put in, {}", line);
        synchronized (LostHooks.class) {
            String before = lost;
            lost = before == null ? line : before + "\n" + line;
        }
        Runnable then = onLost;
        if (then != null) {
            then.run();
        }
    }
}
