package dev.moon.hotwire.redefine;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ReachedValues {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReachedValues.class);

    static final int DEPTH = 3;
    private static final int MOST_WALKED = 20_000;

    private ReachedValues() {
    }

    public static void replay(Object self, String name, String desc) {
        Method hook;
        try {
            hook = findMethod(self.getClass(), name, desc);
        } catch (LinkageError e) {
            LOGGER.warn("[Hotwire] {} not run again on {}: {}", name, self.getClass().getName(), e.toString());
            return;
        }
        if (hook == null || hook.getParameterCount() != 1) {
            return;
        }
        List<Object> found = findReached(self, hook.getParameterTypes()[0]);
        if (found.size() != 1) {
            LOGGER.info("[Hotwire] {} not run again on {}: {} objects of its type within reach", name,
                    self.getClass().getName(), found.size());
            return;
        }
        try {
            hook.setAccessible(true);
            hook.invoke(Modifier.isStatic(hook.getModifiers()) ? null : self, found.getFirst());
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.debug("[Hotwire] {} could not run again on {}: {}", name, self.getClass().getName(), e.toString());
        }
    }

    private static @Nullable Method findMethod(Class<?> type, String name, String desc) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            for (Method method : at.getDeclaredMethods()) {
                if (method.getName().equals(name) && Type.getMethodDescriptor(method).equals(desc)) {
                    return method;
                }
            }
        }
        return null;
    }

    static List<Object> findReached(Object self, Class<?> type) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> found = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Object> level = new ArrayDeque<>(List.of(self));
        seen.add(self);
        for (int depth = 0; depth < DEPTH && !level.isEmpty() && seen.size() < MOST_WALKED; depth++) {
            ArrayDeque<Object> next = new ArrayDeque<>();
            for (Object holder : level) {
                for (Object value : readFields(holder)) {
                    if (type.isInstance(value) && !isJdk(value.getClass())) {
                        found.add(value);
                    }
                    if (seen.add(value) && !isJdk(value.getClass())) {
                        next.add(value);
                    }
                }
            }
            level = next;
        }
        return new ArrayList<>(found);
    }

    private static List<Object> readFields(Object holder) {
        List<Object> values = new ArrayList<>();
        for (Class<?> at = holder.getClass(); at != null && !isJdk(at); at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()
                        || !field.trySetAccessible()) {
                    continue;
                }
                try {
                    Object value = field.get(holder);
                    if (value != null) {
                        values.add(value);
                    }
                } catch (IllegalAccessException | RuntimeException e) {
                    LOGGER.debug("[Hotwire] {} not read: {}", field, e.toString());
                }
            }
        }
        return values;
    }

    private static boolean isJdk(Class<?> type) {
        String name = type.getName();
        return type.isArray() || name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.")
                || name.startsWith("com.sun.");
    }
}
