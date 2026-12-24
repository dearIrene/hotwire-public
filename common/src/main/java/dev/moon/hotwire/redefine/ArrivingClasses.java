package dev.moon.hotwire.redefine;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ArrivingClasses {
    private static final Logger LOGGER = LoggerFactory.getLogger(ArrivingClasses.class);
    private static final Set<String> NAMES = ConcurrentHashMap.newKeySet();
    private static volatile boolean any;

    private static volatile boolean in;

    private static final ThreadLocal<Boolean> STARTING = ThreadLocal.withInitial(() -> false);

    private ArrivingClasses() {
    }

    public static void add(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                String name = entries.nextElement().getName();
                if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                    NAMES.add(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
                }
            }
            in = false;
            any = true;
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not be listed, so other mods may find its classes before its add ends",
                    jar.getFileName(), e);
        }
    }

    public static void clear() {
        any = false;
        NAMES.clear();
    }

    public static void markIn() {
        in = true;
    }

    public static boolean isIn() {
        return in;
    }

    public static boolean isAny() {
        return any;
    }

    public static boolean isArriving(String binaryName) {
        return any && NAMES.contains(binaryName);
    }

    public static void runStart(Runnable start) {
        boolean was = STARTING.get();
        STARTING.set(true);
        try {
            start.run();
        } finally {
            STARTING.set(was);
        }
    }

    public static boolean isStarting() {
        return STARTING.get();
    }

    public static boolean isLeftByArriving(@Nullable Object typeAndCodec) {
        return any && findMakers(typeAndCodec).stream().anyMatch(ArrivingClasses::isOfArriving);
    }

    public static List<Class<?>> findMakers(@Nullable Object typeAndCodec) {
        List<Class<?>> makers = new ArrayList<>();
        if (typeAndCodec == null || !typeAndCodec.getClass().isRecord()) {
            return makers;
        }
        for (Object part : readFields(typeAndCodec)) {
            makers.add(part.getClass());
            readFields(part).forEach(held -> makers.add(held.getClass()));
        }
        return makers;
    }

    private static List<Object> readFields(Object of) {
        List<Object> held = new ArrayList<>();
        for (Field field : of.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive() || !field.trySetAccessible()) {
                continue;
            }
            try {
                Object value = field.get(of);
                if (value != null) {
                    held.add(value);
                }
            } catch (IllegalAccessException e) {
                LOGGER.debug("[Hotwire] {} was not read: {}", field, e.toString());
            }
        }
        return held;
    }

    private static boolean isOfArriving(Class<?> type) {
        String name = type.getName();
        int lambda = name.indexOf("$$Lambda");
        return isArriving(lambda < 0 ? name : name.substring(0, lambda));
    }
}
