package dev.moon.hotwire.registration;

import dev.moon.hotwire.report.Causes;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DeadRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(DeadRenderer.class);
    private static final String SODIUM = "net.caffeinemc.mods.sodium.client.render.";

    private DeadRenderer() {
    }

    public static boolean renewAfter(Throwable thrown, ClassLoader game) {
        for (Throwable at : Causes.list(thrown)) {
            for (StackTraceElement frame : at.getStackTrace()) {
                if (frame.getClassName().startsWith(SODIUM)) {
                    return renew(game);
                }
            }
        }
        return false;
    }

    private static boolean renew(ClassLoader game) {
        try {
            return renew(Class.forName(SODIUM + "SodiumWorldRenderer", false, game));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] Sodium's stopped renderer could not be made anew", e);
            return false;
        }
    }

    static boolean renew(Class<?> type) throws ReflectiveOperationException {
        Object renderer = type.getMethod("instanceNullable").invoke(null);
        Field held = open(type, "renderSectionManager");
        Object sections = renderer == null ? null : held.get(renderer);
        if (sections == null || isRunning(sections)) {
            return false;
        }

        delete(sections, "regions");
        delete(sections, "chunkRenderer");
        held.set(renderer, null);
        type.getMethod("reload").invoke(renderer);
        LOGGER.info("[Hotwire] Sodium's renderer, stopped part way by a throw, is made anew");
        return true;
    }

    private static boolean isRunning(Object sections) throws ReflectiveOperationException {
        Object builder = open(sections.getClass(), "builder").get(sections);
        Object queue = builder == null ? null : open(builder.getClass(), "queue").get(builder);
        if (queue == null) {
            return true;
        }
        Method running = queue.getClass().getMethod("isRunning");
        running.setAccessible(true);
        return (Boolean) running.invoke(queue);
    }

    private static void delete(Object sections, String part) {
        try {
            Object held = open(sections.getClass(), part).get(sections);
            if (held != null) {
                Method delete = held.getClass().getMethod("delete");
                delete.setAccessible(true);
                delete.invoke(held);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.info("[Hotwire] the {} of Sodium's stopped renderer stay in memory: {}", part, e.toString());
        }
    }

    private static Field open(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
