package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.config.OptionLines;
import dev.moon.hotwire.fabric.version.Spellings;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;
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
        Object answers = Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access},
                (proxy, method, args) -> answer(method, args, names, proxy, answered));
        try {
            process.setAccessible(true);
            process.invoke(options, answers);
            LOGGER.info("[Hotwire] {} keys added live read their saved lines again: {}", names.size(), answered);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the saved lines of {} keys added live could not be read: {}", names.size(),
                    e.toString());
        }
    }

    @SuppressWarnings({"unchecked", "ReferenceEquality"})
    private static @Nullable Object answer(Method method, Object @Nullable [] args, Set<String> names, Object proxy,
            Set<String> answered) {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> args != null && args[0] == proxy;
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "LateOptionLines";
            };
        }
        if (args == null || args.length < 2 || !(args[0] instanceof String line)) {
            return null;
        }

        if (method.getReturnType() == void.class) {
            return null;
        }
        String saved = names.stream().anyMatch(line::endsWith) ? OptionLines.find(line) : null;
        if (saved == null) {
            return args[1];
        }
        answered.add(line);
        try {
            if (args.length == 4) {
                return ((Function<String, Object>) args[2]).apply(saved);
            }
            Class<?> type = method.getReturnType();
            if (type == String.class) {
                return saved;
            } else if (type == int.class) {
                return Integer.parseInt(saved);
            } else if (type == float.class) {
                return Float.parseFloat(saved);
            } else if (type == boolean.class) {
                return Boolean.parseBoolean(saved);
            }
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] the saved {} could not be read, so it keeps what it holds: {}", line, e.toString());
        }
        return args[1];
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
