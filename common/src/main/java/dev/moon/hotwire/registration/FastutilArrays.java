package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.PlainTypes;
import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.redefine.FieldSlots;
import java.lang.reflect.Array;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

final class FastutilArrays {
    static final long CHANGING = Fingerprints.UNKNOWN;

    private FastutilArrays() {
    }

    private enum Kind { HASH_MAP, HASH_SET, ARRAY_MAP, ARRAY_LIST, ARRAY_SET }

    private record Shape(Kind kind, FieldSlots.Slot keys, FieldSlots.@Nullable Slot values,
            FieldSlots.@Nullable Slot nullKey, FieldSlots.Slot size, boolean linked) {
    }

    private static final ClassMemo<Optional<Shape>> SHAPES = new ClassMemo<>() {
        @Override
        protected Optional<Shape> computeValue(Class<?> type) {
            return Optional.ofNullable(findShape(type));
        }
    };

    private static @Nullable Shape findShape(Class<?> type) {
        if (PlainTypes.findFastutilTypes(type.getName()) < 0 || type.getName().contains("$")) {
            return null;
        }
        FieldSlots.Slot keys = null;
        FieldSlots.Slot values = null;
        FieldSlots.Slot nullKey = null;
        FieldSlots.Slot size = null;
        FieldSlots.Slot list = null;
        boolean linked = false;
        List<FieldSlots.Slot> fields = Fields.getDeclared(type);
        for (int at = 0; at < fields.size(); at++) {
            FieldSlots.Slot field = fields.get(at);
            if (field.isStatic()) {
                continue;
            }

            boolean flat = field.getType().isArray() && !field.getType().getComponentType().isArray();
            switch (field.getName()) {
                case "key" -> keys = flat ? field : null;
                case "value" -> values = flat ? field : null;
                case "containsNullKey", "containsNull" -> nullKey = field.getType() == boolean.class ? field : null;
                case "size" -> size = field.getType() == int.class ? field : null;
                case "a" -> list = flat ? field : null;
                case "link" -> linked = true;
                default -> {
                }
            }
        }
        if (size == null) {
            return null;
        }
        if (list != null && keys == null) {
            Kind kind = List.class.isAssignableFrom(type) ? Kind.ARRAY_LIST
                    : Set.class.isAssignableFrom(type) ? Kind.ARRAY_SET : null;
            return kind == null ? null : new Shape(kind, list, null, null, size, false);
        }
        if (keys == null) {
            return null;
        }
        if (nullKey != null) {
            return new Shape(values != null ? Kind.HASH_MAP : Kind.HASH_SET, keys, values, nullKey, size, linked);
        }

        return values != null && type.getName().endsWith("ArrayMap")
                ? new Shape(Kind.ARRAY_MAP, keys, values, null, size, false) : null;
    }

    private static @Nullable Shape shapeOf(Object container) {
        Class<?> type = container.getClass();
        return PlainTypes.findFastutilTypes(type.getName()) >= 0 ? SHAPES.get(type).orElse(null) : null;
    }

    static boolean isRead(Object container) {
        return shapeOf(container) != null;
    }

    static long print(Object container) {
        Shape shape = shapeOf(container);
        if (shape == null) {
            return CHANGING;
        }
        try {
            Object keys = shape.keys().get(container);
            Object values = shape.values() == null ? null : shape.values().get(container);
            if (!(shape.size().get(container) instanceof Integer size) || keys == null
                    || (shape.values() != null && values == null)) {
                return CHANGING;
            }
            int length = Array.getLength(keys);
            if (values != null && Array.getLength(values) != length) {
                return CHANGING;
            }
            long print = size;
            switch (shape.kind()) {
                case ARRAY_LIST -> {
                    if (size > length) {
                        return CHANGING;
                    }
                    for (int at = 0; at < size; at++) {
                        print = print * 31 + hashAt(keys, at);
                    }
                }
                case ARRAY_SET, ARRAY_MAP -> {
                    if (size > length) {
                        return CHANGING;
                    }
                    for (int at = 0; at < size; at++) {
                        print += Fingerprints.mix(entryHash(keys, values, at));
                    }
                }
                case HASH_MAP, HASH_SET -> {
                    int found = 0;

                    for (int at = 0; at < length - 1; at++) {
                        if (isTaken(keys, at)) {
                            found++;
                            print += Fingerprints.mix(entryHash(keys, values, at));
                        }
                    }
                    if (hasNullKey(shape, container)) {
                        found++;
                        print += Fingerprints.mix(entryHash(keys, values, length - 1));
                    }
                    if (found != size) {
                        return CHANGING;
                    }
                }
            }
            return print;
        } catch (IllegalAccessException | RuntimeException e) {
            return CHANGING;
        }
    }

    static boolean forEachObject(Object container, Consumer<Object> each) {
        Shape shape = shapeOf(container);
        if (shape == null || shape.linked()) {
            return false;
        }
        try {
            Object keys = shape.keys().get(container);
            Object values = shape.values() == null ? null : shape.values().get(container);
            if (!(shape.size().get(container) instanceof Integer size) || keys == null
                    || (shape.values() != null && values == null)) {
                return false;
            }
            int length = Array.getLength(keys);
            Object read = values != null ? values : keys;
            if (!(read instanceof Object[] objects)) {
                return values == null || Array.getLength(values) == length;
            }
            if (objects.length != length) {
                return false;
            }
            switch (shape.kind()) {
                case ARRAY_LIST, ARRAY_SET, ARRAY_MAP -> {
                    if (size > length) {
                        return false;
                    }
                    for (int at = 0; at < size; at++) {
                        each.accept(objects[at]);
                    }
                }
                case HASH_MAP, HASH_SET -> {
                    if (hasNullKey(shape, container)) {
                        each.accept(objects[length - 1]);
                    }
                    for (int at = length - 2; at >= 0; at--) {
                        if (isTaken(keys, at)) {
                            each.accept(objects[at]);
                        }
                    }
                }
            }
            return true;
        } catch (IllegalAccessException | RuntimeException e) {
            return false;
        }
    }

    static boolean forEachEntry(Object container, BiConsumer<@Nullable Object, @Nullable Object> each) {
        Shape shape = shapeOf(container);
        FieldSlots.Slot valueSlot = shape == null ? null : shape.values();
        if (shape == null || valueSlot == null || shape.linked()) {
            return false;
        }
        try {
            Object keys = shape.keys().get(container);
            Object values = valueSlot.get(container);
            if (!(shape.size().get(container) instanceof Integer size) || keys == null || values == null) {
                return false;
            }
            int length = Array.getLength(keys);
            if (Array.getLength(values) != length) {
                return false;
            }
            if (shape.kind() == Kind.ARRAY_MAP) {
                if (size > length) {
                    return false;
                }
                for (int at = 0; at < size; at++) {
                    each.accept(boxAt(keys, at), boxAt(values, at));
                }
                return true;
            }
            if (hasNullKey(shape, container)) {
                each.accept(boxAt(keys, length - 1), boxAt(values, length - 1));
            }
            for (int at = length - 2; at >= 0; at--) {
                if (isTaken(keys, at)) {
                    each.accept(boxAt(keys, at), boxAt(values, at));
                }
            }
            return true;
        } catch (IllegalAccessException | RuntimeException e) {
            return false;
        }
    }

    private static @Nullable Object boxAt(Object array, int at) {
        return switch (array) {
            case Object[] all -> all[at];
            case int[] all -> Integer.valueOf(all[at]);
            case long[] all -> Long.valueOf(all[at]);
            case short[] all -> Short.valueOf(all[at]);
            case byte[] all -> Byte.valueOf(all[at]);
            case char[] all -> Character.valueOf(all[at]);
            case float[] all -> Float.valueOf(all[at]);
            case double[] all -> Double.valueOf(all[at]);
            case boolean[] all -> Boolean.valueOf(all[at]);
            default -> null;
        };
    }

    private static boolean hasNullKey(Shape shape, Object container) throws IllegalAccessException {
        FieldSlots.Slot nullKey = shape.nullKey();
        return nullKey != null && Boolean.TRUE.equals(nullKey.get(container));
    }

    private static boolean isTaken(Object keys, int at) {
        return switch (keys) {
            case Object[] all -> all[at] != null;
            case int[] all -> all[at] != 0;
            case long[] all -> all[at] != 0;
            case short[] all -> all[at] != 0;
            case byte[] all -> all[at] != 0;
            case char[] all -> all[at] != 0;
            case float[] all -> Float.floatToIntBits(all[at]) != 0;
            case double[] all -> Double.doubleToLongBits(all[at]) != 0;
            case boolean[] all -> all[at];
            default -> false;
        };
    }

    private static long entryHash(Object keys, @Nullable Object values, int at) {
        return values == null ? hashAt(keys, at) : hashAt(keys, at) * 31L + hashAt(values, at);
    }

    private static int hashAt(Object array, int at) {
        return switch (array) {
            case Object[] all -> Fingerprints.findPrint(all[at]);
            case int[] all -> Integer.hashCode(all[at]);
            case long[] all -> Long.hashCode(all[at]);
            case short[] all -> Short.hashCode(all[at]);
            case byte[] all -> Byte.hashCode(all[at]);
            case char[] all -> Character.hashCode(all[at]);
            case float[] all -> Float.hashCode(all[at]);
            case double[] all -> Double.hashCode(all[at]);
            case boolean[] all -> Boolean.hashCode(all[at]);
            default -> 0;
        };
    }
}
