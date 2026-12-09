package dev.moon.hotwire.fabric;

import dev.moon.hotwire.classfile.GameNames;

import dev.moon.hotwire.fabric.version.Spellings;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class WorldRendererReset {
    private static final int DEPTH = 6;

    private static final int EACH = 2;
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldRendererReset.class);

    private static volatile boolean closed;

    private WorldRendererReset() {
    }

    static boolean holdsAny(List<Class<?>> types) {
        Minecraft game = Minecraft.getInstance();
        List<Class<?>> mods = types.stream().filter(type -> !isGame(type)).toList();
        if (game.level == null || mods.isEmpty()) {
            return false;
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Class<?>, Integer> queued = new HashMap<>();
        Deque<Object> level = new ArrayDeque<>(List.of(game.levelRenderer));
        for (int depth = 0; depth <= DEPTH && !level.isEmpty(); depth++) {
            Deque<Object> next = new ArrayDeque<>();
            for (Object object : level) {
                if (!seen.add(object)) {
                    continue;
                }
                for (Class<?> type : mods) {
                    if (type.isInstance(object)) {
                        return true;
                    }
                }
                addFields(object, next, queued);
            }
            level = next;
        }
        return false;
    }

    private static void addFields(Object object, Deque<Object> into, Map<Class<?>, Integer> queued) {
        for (Class<?> at = object.getClass(); at != null && !isJdk(at); at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                Object inField = read(field, object);
                if (inField instanceof Object[] array) {
                    for (Object one : array) {
                        offer(one, into, queued);
                    }
                } else {
                    offer(inField, into, queued);
                }
            }
        }
    }

    private static void offer(@Nullable Object object, Deque<Object> into, Map<Class<?>, Integer> queued) {
        if (object != null && !object.getClass().isArray() && !isJdk(object.getClass())
                && !(object instanceof Minecraft) && queued.merge(object.getClass(), 1, Integer::sum) <= EACH) {
            into.add(object);
        }
    }

    private static @Nullable Object read(Field field, Object object) {
        try {
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isGame(Class<?> type) {
        String name = type.getName();
        return GameNames.isGame(name);
    }

    private static boolean isJdk(Class<?> type) {
        String name = type.getName();
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.");
    }

    static void close() {
        Minecraft game = Minecraft.getInstance();
        if (game.level == null || closed) {
            return;
        }
        closed = true;
        try {
            setLevel(game, null);
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] a chunk build under way threw as the world's renderer closed: {}", e.toString());
            try {
                setLevel(game, null);
            } catch (RuntimeException again) {
                LOGGER.debug("[Hotwire] the world's renderer closed part way", again);
            }
        }
        GameParts.getHoldWork().runNextAtFrameEdge(WorldRendererReset::open);
        LOGGER.info("[Hotwire] the world's renderer was closed before the classes that built it change");
    }

    static boolean isClosed() {
        return closed;
    }

    private static void open() {
        Minecraft game = Minecraft.getInstance();
        if (!closed) {
            return;
        }
        closed = false;
        if (game.level != null) {
            setLevel(game, game.level);
        }
    }

    private static void setLevel(Minecraft game, @Nullable ClientLevel level) {
        Spellings.setRendererLevel(game, level);
    }

    static void run() {
        Minecraft game = Minecraft.getInstance();
        if (closed) {
            open();
            return;
        }
        if (game.level == null) {
            return;
        }
        Spellings.markAllChanged(game);
    }
}
