package dev.moon.hotwire.fabric.registration;

import com.mojang.blaze3d.platform.InputConstants;
import dev.moon.hotwire.config.LateLines;
import dev.moon.hotwire.fabric.version.Spellings;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LateOptionLines {
    private static final Logger LOGGER = LoggerFactory.getLogger(LateOptionLines.class);
    private static final Set<String> PENDING = new LinkedHashSet<>();

    private LateOptionLines() {
    }

    static void readLater(String bindingName) {
        boolean first;
        synchronized (PENDING) {
            first = PENDING.isEmpty();
            PENDING.add(bindingName);
        }
        if (first) {
            Spellings.runSoon(LateOptionLines::read);
        }
    }

    private static void read() {
        Set<String> names;
        synchronized (PENDING) {
            names = Set.copyOf(PENDING);
            PENDING.clear();
        }
        Options options = Minecraft.getInstance().options;
        Class<?> access = findFieldAccess();
        Method process = access == null ? null : findProcess(access);
        if (options == null || access == null || process == null) {
            LOGGER.warn("[Hotwire] the saved lines of {} keys added live could not be read through the game's options",
                    names.size());
            return;
        }
        Set<String> answered = new LinkedHashSet<>();
        Object answers = LateLines.answer(access, names, LateOptionLines::isKey, answered);
        try {
            process.setAccessible(true);
            process.invoke(options, answers);
            LOGGER.info("[Hotwire] {} keys added live read their saved lines again: {}", names.size(), answered);
        } catch (InvocationTargetException e) {
            LOGGER.warn("[Hotwire] the saved lines of {} keys added live could not all be read", names.size(),
                    e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the saved lines of {} keys added live could not be read: {}", names.size(),
                    e.toString());
        }
    }

    private static boolean isKey(String saved) {
        try {
            InputConstants.getKey(saved);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static @Nullable Class<?> findFieldAccess() {
        for (Class<?> inner : Options.class.getDeclaredClasses()) {
            if (!inner.isInterface()) {
                continue;
            }
            for (Method method : inner.getDeclaredMethods()) {
                if (method.getReturnType() == int.class && method.getParameterCount() == 2
                        && method.getParameterTypes()[0] == String.class
                        && method.getParameterTypes()[1] == int.class) {
                    return inner;
                }
            }
        }
        return null;
    }

    private static @Nullable Method findProcess(Class<?> access) {
        for (Method method : Options.class.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) && method.getParameterCount() == 1
                    && method.getParameterTypes()[0] == access) {
                return method;
            }
        }
        return null;
    }
}
