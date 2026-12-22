package dev.moon.hotwire.rebuild;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LaunchedExtras {
    private static final Logger LOGGER = LoggerFactory.getLogger(LaunchedExtras.class);
    public static final String STANDARD = "com.llamalad7.mixinextras.";
    private static final String KEY = "MixinExtrasServiceInstance";
    private static final String MARK = ".mixinextras.";
    private static final String BOOTSTRAP = "MixinExtrasBootstrap";
    private static final String SQUARED = "com.bawnorton.mixinsquared.MixinSquaredBootstrap";

    private LaunchedExtras() {
    }

    public static @Nullable Object findActive() {
        try {
            Class<?> services = Class.forName("org.spongepowered.asm.service.MixinService", false,
                    LaunchedExtras.class.getClassLoader());
            Object properties = services.getMethod("getGlobalPropertyService").invoke(null);
            Class<?> type = Class.forName("org.spongepowered.asm.service.IGlobalPropertyService", false,
                    LaunchedExtras.class.getClassLoader());
            Object key = type.getMethod("resolveKey", String.class).invoke(properties, KEY);
            Method get = findGetProperty(type);
            return get == null ? null : unwrap(get.invoke(properties, key));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] the game's MixinExtras could not be read: {}", e.toString());
            return null;
        }
    }

    static @Nullable Object unwrap(@Nullable Object stored) {
        if (stored instanceof Object[] box) {
            return box.length == 0 ? null : box[0];
        }
        return stored;
    }

    private static @Nullable Method findGetProperty(Class<?> type) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals("getProperty") && method.getParameterCount() == 1) {
                return method;
            }
        }
        return null;
    }

    public static String findActivePackage() {
        Object active = findActive();
        String found = active == null ? null : packageOf(active.getClass().getName());
        return found == null ? STANDARD : found;
    }

    static Class<?> findClass(@Nullable Object active, String name) throws ClassNotFoundException {
        String pack = active == null ? null : packageOf(active.getClass().getName());
        ClassLoader loader = active == null ? null : active.getClass().getClassLoader();
        return Class.forName((pack == null ? STANDARD : pack) + name, true,
                loader == null ? LaunchedExtras.class.getClassLoader() : loader);
    }

    public static boolean isNewerThanRunning(String asked) {
        Object active = findActive();
        if (active == null) {
            return false;
        }
        try {
            Class<?> versions = findClass(active, "service.MixinExtrasVersion");
            return compareVersions(asked, String.valueOf(versions.getField("LATEST").get(null))) > 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    static int compareVersions(String one, String other) {
        String[] a = one.replaceFirst("[-+].*", "").split("[.]", -1);
        String[] b = other.replaceFirst("[-+].*", "").split("[.]", -1);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length && a[i].matches("\\d+") ? Integer.parseInt(a[i]) : 0;
            int y = i < b.length && b[i].matches("\\d+") ? Integer.parseInt(b[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    public static @Nullable String packageOf(String dotted) {
        int at = dotted.indexOf(MARK);
        return at < 0 ? null : dotted.substring(0, at + MARK.length());
    }

    public static List<String> findPackages() {
        Set<String> found = new LinkedHashSet<>();
        Object active = findActive();
        String running = active == null ? null : packageOf(active.getClass().getName());
        found.add(running == null ? STANDARD : running);
        if (active != null) {
            for (Object offered : readList(active, "allPackages")) {
                Object value = offered == null ? null : readField(offered, "value");
                if (value instanceof String name) {
                    String dotted = name.replace('/', '.');
                    String own = packageOf(dotted.endsWith(".") ? dotted : dotted + ".");
                    if (own != null) {
                        found.add(own);
                    }
                }
            }
        }
        found.add(STANDARD);
        return List.copyOf(found);
    }

    public static List<String> findBootstraps(ClassLoader loader) {
        List<String> out = new ArrayList<>();
        List<String> wanted = new ArrayList<>();
        findPackages().forEach(pack -> wanted.add(pack + BOOTSTRAP));
        wanted.add(SQUARED);
        for (String bootstrap : wanted) {
            try {
                Class.forName(bootstrap, false, loader);
                out.add(bootstrap);
            } catch (ClassNotFoundException | LinkageError absent) {
            }
        }
        return out;
    }

    public static OptionalInt findActiveVersion() {
        Object active = findActive();
        if (active == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of((int) active.getClass().getMethod("getVersion").invoke(active));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return OptionalInt.empty();
        }
    }

    private static List<?> readList(Object owner, String name) {
        Object value = readField(owner, name);
        return value instanceof List<?> list ? List.copyOf(list) : List.of();
    }

    private static @Nullable Object readField(Object owner, String name) {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException next) {
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}
