package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.redefine.FieldSlots;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.AbstractList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ContainerArrays {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerArrays.class);
    private static final String JDK = "java.util.";

    static final int PLAIN = 1;
    private static final long NONE = -1;
    private static final Set<String> INNER = Set.of("m", "c", "map", "list", "set", "collection");

    private ContainerArrays() {
    }

    interface Classes {
        int tell(Class<?> type, int as);
    }

    private enum Kind { ARRAYS, PAIRS, NODES, FIELDS, INNER }

    private record Shape(Kind kind, long first, long second, long key, long value, long changes) {
        Shape(Kind kind, long first, long second, long changes) {
            this(kind, first, second, NONE, NONE, changes);
        }
    }

    private static final ClassMemo<Optional<Shape>> SHAPES = new ClassMemo<>(true) {
        @Override
        protected Optional<Shape> computeValue(Class<?> type) {
            return Optional.ofNullable(findShape(type));
        }
    };

    @SuppressWarnings("ReferenceEquality")
    static int read(Object container, int items, int values, Classes classes) {
        if (!FieldSlots.readsByPlace()) {
            return 0;
        }
        Object in = container;
        Shape shape = findShapeOf(in);
        while (shape != null && shape.kind() == Kind.INNER) {
            Object inner = FieldSlots.readAt(in, shape.first());
            if (inner == null) {
                return 0;
            }
            in = inner;
            shape = findShapeOf(in);
        }
        if (shape == null) {
            return 0;
        }
        int changes = shape.changes() == NONE ? 0 : FieldSlots.countAt(in, shape.changes());
        Object first = FieldSlots.readAt(in, shape.first());
        int told = switch (shape.kind()) {
            case ARRAYS -> join(readArray(first, items, classes), values == 0 || shape.second() == NONE ? PLAIN
                    : readArray(FieldSlots.readAt(in, shape.second()), values, classes));
            case FIELDS -> join(readOne(first, items, classes),
                    readOne(FieldSlots.readAt(in, shape.second()), values == 0 ? items : values, classes));
            case PAIRS -> first instanceof Object[] pairs ? readPairs(pairs, items, values, classes) : 0;
            case NODES -> first instanceof Object[] table ? readNodes(table, shape, items, values, classes) : 0;
            case INNER -> 0;
        };
        VarHandle.loadLoadFence();
        return FieldSlots.readAt(in, shape.first()) == first && (shape.changes() == NONE
                || FieldSlots.countAt(in, shape.changes()) == changes) ? told : 0;
    }

    private static @Nullable Shape findShapeOf(Object container) {
        return SHAPES.get(container.getClass()).orElse(null);
    }

    private static int join(int one, int other) {
        return one == 0 || other == 0 ? 0 : one | other;
    }

    private static int readOne(@Nullable Object one, int as, Classes classes) {
        return one == null ? PLAIN : classes.tell(one.getClass(), as);
    }

    static int readArray(@Nullable Object array, int as, Classes classes) {
        if (!(array instanceof Object[] items)) {
            return PLAIN;
        }
        Class<?> last = null;
        int told = PLAIN;
        for (Object item : items) {
            if (item != null && item.getClass() != last) {
                last = item.getClass();
                int by = classes.tell(last, as);
                if (by == 0) {
                    return 0;
                }
                told |= by;
            }
        }
        return told;
    }

    private static int readPairs(Object[] pairs, int keys, int values, Classes classes) {
        Class<?> lastKey = null;
        Class<?> lastValue = null;
        int told = PLAIN;
        for (int at = 0; at + 1 < pairs.length; at += 2) {
            Object key = pairs[at];
            if (key != null && key.getClass() != lastKey) {
                lastKey = key.getClass();
                int by = classes.tell(lastKey, keys);
                if (by == 0) {
                    return 0;
                }
                told |= by;
            }
            Object value = values == 0 ? null : pairs[at + 1];
            if (value != null && value.getClass() != lastValue) {
                lastValue = value.getClass();
                int by = classes.tell(lastValue, values);
                if (by == 0) {
                    return 0;
                }
                told |= by;
            }
        }
        return told;
    }

    private static int readNodes(Object[] table, Shape shape, int keys, int values, Classes classes) {
        boolean shared = shape.changes() == NONE;
        Class<?> lastKey = null;
        Class<?> lastValue = null;
        int told = PLAIN;
        for (Object head : table) {
            for (Object node = head; node != null; node = FieldSlots.readAt(node, shape.second())) {
                Object key = FieldSlots.readAt(node, shape.key());
                if (key == null && shared) {
                    return 0;
                }
                if (key != null && key.getClass() != lastKey) {
                    lastKey = key.getClass();
                    int by = classes.tell(lastKey, keys);
                    if (by == 0) {
                        return 0;
                    }
                    told |= by;
                }
                Object value = values == 0 ? null : FieldSlots.readAt(node, shape.value());
                if (value != null && value.getClass() != lastValue) {
                    lastValue = value.getClass();
                    int by = classes.tell(lastValue, values);
                    if (by == 0) {
                        return 0;
                    }
                    told |= by;
                }
            }
        }
        return told;
    }

    private static @Nullable Shape findShape(Class<?> type) {
        String name = type.getName();
        try {
            if (type.getClassLoader() == null && name.startsWith(JDK)) {
                return findOfJdk(type, name.substring(JDK.length()));
            }
            List<FieldSlots.Slot> arrays = FastutilArrays.findArrays(type);
            if (!arrays.isEmpty()) {
                return new Shape(Kind.ARRAYS, find(arrays.getFirst()), arrays.size() == 1 ? NONE
                        : find(arrays.getLast()), NONE);
            }
            return FastutilArrays.isView(type) ? findInner(type) : null;
        } catch (NoSuchFieldException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] {} is read through its own methods: {}", name, e.toString());
            return null;
        }
    }

    private static @Nullable Shape findOfJdk(Class<?> type, String name) throws NoSuchFieldException {
        if (name.startsWith("Collections$")) {
            return findInner(type);
        }
        return switch (name) {
            case "ArrayList" -> new Shape(Kind.ARRAYS, findArray(type, "elementData"), NONE,
                    find(AbstractList.class, "modCount"));
            case "Arrays$ArrayList" -> new Shape(Kind.ARRAYS, findArray(type, "a"), NONE, NONE);
            case "concurrent.CopyOnWriteArrayList" -> new Shape(Kind.ARRAYS, findArray(type, "array"), NONE, NONE);
            case "ImmutableCollections$ListN", "ImmutableCollections$SetN" ->
                    new Shape(Kind.ARRAYS, findArray(type, "elements"), NONE, NONE);
            case "EnumMap" -> new Shape(Kind.ARRAYS, findArray(type, "keyUniverse"), findArray(type, "vals"), NONE);
            case "ImmutableCollections$List12", "ImmutableCollections$Set12" ->
                    new Shape(Kind.FIELDS, find(type, "e0"), find(type, "e1"), NONE);
            case "ImmutableCollections$Map1" -> new Shape(Kind.FIELDS, find(type, "k0"), find(type, "v0"), NONE);
            case "ImmutableCollections$MapN" -> new Shape(Kind.PAIRS, findArray(type, "table"), NONE, NONE);
            case "IdentityHashMap" ->
                    new Shape(Kind.PAIRS, findArray(type, "table"), NONE, find(type, "modCount"));
            case "HashMap", "LinkedHashMap" -> findNodes(HashMap.class, "value", find(HashMap.class, "modCount"));
            case "concurrent.ConcurrentHashMap" -> findNodes(ConcurrentHashMap.class, "val", NONE);
            case "HashSet", "LinkedHashSet" -> new Shape(Kind.INNER, find(HashSet.class, "map"), NONE, NONE);
            case "concurrent.CopyOnWriteArraySet" -> new Shape(Kind.INNER, find(type, "al"), NONE, NONE);
            case "concurrent.ConcurrentHashMap$KeySetView" ->
                    new Shape(Kind.INNER, find(type.getSuperclass(), "map"), NONE, NONE);
            default -> null;
        };
    }

    private static Shape findNodes(Class<?> map, String value, long changes) throws NoSuchFieldException {
        long table = findArray(map, "table");
        Class<?> node = map.getDeclaredField("table").getType().getComponentType();
        return new Shape(Kind.NODES, table, find(node, "next"), find(node, "key"), find(node, value), changes);
    }

    private static @Nullable Shape findInner(Class<?> view) throws NoSuchFieldException {
        for (Class<?> at = view; at != null && at != Object.class; at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && INNER.contains(field.getName())) {
                    return new Shape(Kind.INNER, find(at, field.getName()), NONE, NONE);
                }
            }
        }
        return null;
    }

    private static long findArray(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        if (!Object[].class.isAssignableFrom(field.getType())) {
            throw new NoSuchFieldException(owner.getName() + "." + name + " is no array of objects");
        }
        return find(owner, name);
    }

    private static long find(FieldSlots.Slot field) throws NoSuchFieldException {
        return find(field.getDeclaringClass(), field.getName());
    }

    private static long find(Class<?> owner, String name) throws NoSuchFieldException {
        return FieldSlots.findPlace(owner, name);
    }
}
