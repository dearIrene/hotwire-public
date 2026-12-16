package dev.moon.hotwire.redefine;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.Enumeration;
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
        if (typeAndCodec == null || !any || !typeAndCodec.getClass().isRecord()) {
            return false;
        }
        for (RecordComponent component : typeAndCodec.getClass().getRecordComponents()) {
            if (!component.getName().equals("codec")) {
                continue;
            }
            try {
                Object codec = component.getAccessor().invoke(typeAndCodec);
                return codec != null && (isOfArriving(codec) || holdsArriving(codec));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }
        return false;
    }

    private static boolean holdsArriving(Object codec) throws IllegalAccessException {
        for (Field field : codec.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive() || !field.trySetAccessible()) {
                continue;
            }
            Object held = field.get(codec);
            if (held != null && isOfArriving(held)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isOfArriving(Object value) {
        String name = value.getClass().getName();
        int lambda = name.indexOf("$$Lambda");
        return isArriving(lambda < 0 ? name : name.substring(0, lambda));
    }
}
