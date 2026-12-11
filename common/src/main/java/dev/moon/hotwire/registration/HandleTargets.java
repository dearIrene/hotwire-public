package dev.moon.hotwire.registration;

import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class HandleTargets {
    private static final Logger LOGGER = LoggerFactory.getLogger(HandleTargets.class);

    private static final int DEPTH = 6;
    private static volatile @Nullable Method declaringOf;
    private static volatile boolean asked;

    private HandleTargets() {
    }

    static @Nullable Class<?> find(MethodHandle handle, Instrumentation instrumentation) {
        Method declaring = open(instrumentation);
        return declaring == null ? null : find(handle, declaring, 0);
    }

    private static @Nullable Class<?> find(Object value, Method declaring, int depth) {
        if (depth > DEPTH) {
            return null;
        }
        for (Class<?> at = value.getClass(); at != null && at.getName().startsWith("java.lang.invoke."); at =
                at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object inner = field.get(value);
                    if (inner == null) {
                        continue;
                    }
                    if (inner.getClass().getName().equals("java.lang.invoke.MemberName")) {
                        Object owner = declaring.invoke(inner);
                        if (owner instanceof Class<?> type) {
                            return type;
                        }
                    } else if (inner instanceof MethodHandle wrapped) {
                        Class<?> found = find(wrapped, declaring, depth + 1);
                        if (found != null) {
                            return found;
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static @Nullable Method open(Instrumentation instrumentation) {
        if (!asked) {
            synchronized (HandleTargets.class) {
                if (!asked) {
                    try {
                        instrumentation.redefineModule(Object.class.getModule(), Set.of(), Map.of(),
                                Map.of("java.lang.invoke", Set.of(HandleTargets.class.getModule())), Set.of(),
                                Map.of());
                        Method method = Class.forName("java.lang.invoke.MemberName").getDeclaredMethod(
                                "getDeclaringClass");
                        method.setAccessible(true);
                        declaringOf = method;
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        LOGGER.info("[Hotwire] method handles mods keep are not looked into: {}", e.toString());
                    }
                    asked = true;
                }
            }
        }
        return declaringOf;
    }
}
