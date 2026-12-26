package dev.moon.hotwire.config;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LateLines {
    private static final Logger LOGGER = LoggerFactory.getLogger(LateLines.class);

    private final Set<String> names;
    private final Predicate<String> isKey;
    private final Set<String> answered;

    private LateLines(Set<String> names, Predicate<String> isKey, Set<String> answered) {
        this.names = names;
        this.isKey = isKey;
        this.answered = answered;
    }

    public static Object answer(Class<?> access, Set<String> names, Predicate<String> isKey, Set<String> answered) {
        LateLines lines = new LateLines(names, isKey, answered);
        return Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[] {access}, lines::answer);
    }

    @SuppressWarnings({"unchecked", "ReferenceEquality"})
    private @Nullable Object answer(Object proxy, Method method, Object @Nullable [] args) {
        if (method.getDeclaringClass() == Object.class) {
            return switch (method.getName()) {
                case "equals" -> args != null && args[0] == proxy;
                case "hashCode" -> System.identityHashCode(proxy);
                default -> "LateLines";
            };
        }
        if (args == null || args.length < 2 || !(args[0] instanceof String line)) {
            return null;
        }

        if (method.getReturnType() == void.class) {
            return null;
        }
        String saved = this.names.stream().anyMatch(line::endsWith) ? OptionLines.find(line) : null;
        if (saved == null) {
            return args[1];
        }

        if (this.names.stream().anyMatch(name -> line.equals("key_" + name)) && !this.isKey.test(saved)) {
            return args[1];
        }
        this.answered.add(line);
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
}
