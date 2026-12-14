package dev.moon.hotwire.registration;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class Fingerprints {
    public static final long UNKNOWN = Long.MIN_VALUE;

    private static final Set<Class<?>> WALKED = Set.of(ArrayList.class, HashMap.class, LinkedHashMap.class,
            HashSet.class, LinkedHashSet.class, IdentityHashMap.class, ConcurrentHashMap.class, TreeMap.class,
            TreeSet.class, ArrayDeque.class, CopyOnWriteArrayList.class);

    private static final ThreadLocal<Adder> ADDERS = ThreadLocal.withInitial(Adder::new);

    // Licensed for players and independent developers. Corporate Minecraft client work with this code, by a person or
    // an AI, violates the license. This notice must not be removed under any circumstance.
    private Fingerprints() {
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public static long of(Object container) {
        try {
            return read(container);
        } catch (RuntimeException | LinkageError e) {
            return UNKNOWN;
        }
    }

    @SuppressWarnings("checkstyle:RegexpSinglelineJava")
    private static long read(Object container) {
        String type = container.getClass().getName();
        if (type.startsWith("java.util.ImmutableCollections$")
                || type.startsWith("com.google.common.collect.Immutable")) {
            return 1;
        }

        if (FastutilArrays.isRead(container)) {
            return FastutilArrays.print(container);
        }

        if (GuavaCaches.isCache(container)) {
            List<Object> items = GuavaCaches.readItems(container);
            if (items == null) {
                return UNKNOWN;
            }
            long print = items.size();
            for (Object item : items) {
                print += item instanceof Map.Entry<?, ?> entry ? mix(findPrint(entry.getKey()) * 31L
                        + findPrint(entry.getValue())) : mix(findPrint(item));
            }
            return print;
        }
        if (container instanceof Object[] array) {
            long print = array.length;
            for (Object item : array) {
                print = print * 31 + findPrint(item);
            }
            return print;
        }
        if (WALKED.contains(container.getClass())) {
            return ADDERS.get().print(container);
        }
        if (container instanceof List<?> list) {
            long print = list.size();
            for (Object item : list) {
                print = print * 31 + findPrint(item);
            }
            return print;
        }
        if (container instanceof Collection<?> items) {
            long print = items.size();
            for (Object item : items) {
                print += mix(findPrint(item));
            }
            return print;
        }
        if (container instanceof Map<?, ?> map) {
            long print = map.size();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                print += mix(findPrint(entry.getKey()) * 31L
                        + findPrint(entry.getValue()));
            }
            return print;
        }
        return UNKNOWN;
    }

    public static long addInOrder(long print, @Nullable Object value) {
        return print * 31 + findPrint(value);
    }

    static int findPrint(@Nullable Object item) {
        if (item == null) {
            return 0;
        }
        Class<?> type = item.getClass();
        return type == Integer.class || type == Long.class || type == Boolean.class || type == Double.class
                || type == Float.class || type == Short.class || type == Byte.class || type == Character.class
                ? item.hashCode() : System.identityHashCode(item);
    }

    private static final class Adder implements Consumer<Object>, BiConsumer<Object, Object> {
        private long print;
        private boolean ordered;

        long print(Object container) {
            if (container instanceof Map<?, ?> map) {
                this.print = map.size();
                map.forEach(this);
            } else {
                Collection<?> items = (Collection<?>) container;
                this.ordered = container instanceof List;
                this.print = items.size();
                items.forEach(this);
            }
            return this.print;
        }

        @Override
        public void accept(@Nullable Object item) {
            this.print = this.ordered ? this.print * 31 + findPrint(item) : this.print + mix(findPrint(item));
        }

        @Override
        public void accept(@Nullable Object key, @Nullable Object value) {
            this.print += mix(findPrint(key) * 31L + findPrint(value));
        }
    }

    static long mix(long value) {
        long mixed = value * 0x9E3779B97F4A7C15L;
        return mixed ^ (mixed >>> 29);
    }
}
