package dev.moon.hotwire.fabric.registration;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.jspecify.annotations.Nullable;

public final class EventShape {
    private static final String PACKAGE = "net.fabricmc.fabric.impl.base.event.";
    private static final @Nullable Field LISTENERS;
    private static final @Nullable Field SIZE;
    private static final @Nullable Method REBUILD;
    private static final @Nullable Method UPDATE;

    static {
        Class<?> phase = find("EventPhaseData");
        Class<?> event = find("ArrayBackedEvent");
        LISTENERS = findField(phase, "listeners");
        SIZE = findField(phase, "size");
        REBUILD = findMethod(event, "rebuildInvoker", int.class);
        UPDATE = findMethod(event, "update");
    }

    private EventShape() {
    }

    private static @Nullable Class<?> find(String name) {
        try {
            return Class.forName(PACKAGE + name, false, EventShape.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static @Nullable Field findField(@Nullable Class<?> type, String name) {
        try {
            Field field = type == null ? null : type.getDeclaredField(name);
            if (field != null) {
                field.setAccessible(true);
            }
            return field;
        } catch (NoSuchFieldException | RuntimeException e) {
            return null;
        }
    }

    private static @Nullable Method findMethod(@Nullable Class<?> type, String name, Class<?>... parameters) {
        try {
            Method method = type == null ? null : type.getDeclaredMethod(name, parameters);
            if (method != null) {
                method.setAccessible(true);
            }
            return method;
        } catch (NoSuchMethodException | RuntimeException e) {
            return null;
        }
    }

    static boolean isCounted() {
        return SIZE != null && UPDATE != null && LISTENERS == null;
    }

    public static @Nullable String findFault() {
        if (find("ArrayBackedEvent") == null) {
            return "Fabric API's events are not where this Hotwire looks for them";
        }
        boolean arrays = LISTENERS != null && REBUILD != null;
        return arrays || isCounted() ? null : "Fabric API's events are kept in a way this Hotwire does not know (its"
                + " phases have " + (LISTENERS != null ? "" : "no ") + "listeners and " + (SIZE != null ? "a" : "no")
                + " size)";
    }

    static Object[] getListeners(Object phase) {
        try {
            return (Object[]) findMember(LISTENERS).get(phase);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setListeners(Object phase, Object[] listeners) {
        try {
            findMember(LISTENERS).set(phase, listeners);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static int getSize(Object phase) {
        try {
            return findMember(SIZE).getInt(phase);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setSize(Object phase, int size) {
        try {
            findMember(SIZE).setInt(phase, size);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    static void rebuild(Object event, int total) {
        try {
            if (isCounted()) {
                findMember(UPDATE).invoke(event);
            } else {
                findMember(REBUILD).invoke(event, total);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e.getCause() != null ? e.getCause() : e);
        }
    }

    private static <T> T findMember(@Nullable T member) {
        if (member == null) {
            throw new IllegalStateException("Fabric API's events are not of the shape asked for");
        }
        return member;
    }
}
