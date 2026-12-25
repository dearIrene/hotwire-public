package dev.moon.hotwire.registration;

import com.google.common.collect.ImmutableCollection;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.classfile.PlainTypes;
import dev.moon.hotwire.concurrent.LazyList;
import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import java.lang.reflect.Constructor;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CollectionParts {
    private static final Logger LOGGER = LoggerFactory.getLogger(CollectionParts.class);

    private static final int CHANGED_READS = 20;

    private static final int BROKEN_READS = 3;

    private static final Object FIXED_PROBE = new Object();

    private CollectionParts() {
    }

    private static final String JDK_IMMUTABLE = List.of().getClass().getNestHost().getName() + "$";
    private static final String JDK_UNMODIFIABLE = Collections.class.getName() + "$Unmodifiable";
    private static final Set<String> JDK_FIXED = Set.of(Collections.singletonList(0).getClass().getName(),
            Collections.nCopies(1, 0).getClass().getName(), Arrays.asList(0).getClass().getName(),
            Collections.emptyList().getClass().getName());
    private static final ClassMemo<Boolean> REFUSES = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            String name = type.getName();
            return name.startsWith(JDK_IMMUTABLE) || name.startsWith(JDK_UNMODIFIABLE) || JDK_FIXED.contains(name)
                    || ImmutableCollection.class.isAssignableFrom(type);
        }
    };

    private static final ClassMemo<Boolean> PRIMITIVE_ONLY = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return PlainTypes.isPrimitiveCollection(type.getName());
        }
    };

    private static final ClassMemo<List<FieldSlots.Slot>> LAZIES = new ClassMemo<>() {
        @Override
        protected List<FieldSlots.Slot> computeValue(Class<?> type) {
            return Fields.getReferenceFields(type, false).stream()
                    .filter(field -> field.getType().getName().equals("kotlin.Lazy")).toList();
        }
    };

    static boolean isLazy(Class<?> type) {
        return type == LazyList.class || !LAZIES.get(type).isEmpty();
    }

    static boolean isUnmade(Object collection) {
        if (collection instanceof LazyList<?> list) {
            return !list.isMade();
        }
        for (FieldSlots.Slot field : LAZIES.get(collection.getClass())) {
            try {
                Object lazy = field.get(collection);
                if (lazy != null && Boolean.FALSE.equals(field.getType().getMethod("isInitialized").invoke(lazy))) {
                    return true;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            }
        }
        return false;
    }

    private static final ClassMemo<Boolean> REFUSES_PUT = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("put", Object.class, Object.class).getDeclaringClass() == AbstractMap.class;
            } catch (NoSuchMethodException | LinkageError e) {
                return true;
            }
        }
    };

    static boolean takesNoPut(Map<?, ?> map) {
        return REFUSES_PUT.get(map.getClass());
    }

    private static final ClassMemo<Boolean> HOLDS_NO_TAKE = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> slot = type.getComponentType();
            return slot != null && !slot.isPrimitive() && !slot.isInterface() && slot != Object.class
                    && slot != Record.class && !slot.isRecord();
        }
    };

    private static final Set<Object> WHOLE = Collections.synchronizedSet(
            Collections.newSetFromMap(new IdentityHashMap<>()));

    public static void leaveWhole(Object collection) {
        WHOLE.add(collection);
    }

    static Set<Object> findLeftWhole() {
        Set<Object> whole = Collections.newSetFromMap(new IdentityHashMap<>());
        synchronized (WHOLE) {
            whole.addAll(WHOLE);
        }
        return whole;
    }

    static boolean holdsNothingToTake(Class<?> type) {
        return PRIMITIVE_ONLY.get(type) || (Object[].class.isAssignableFrom(type) && HOLDS_NO_TAKE.get(type));
    }

    static boolean isNeverChanged(Class<?> type) {
        return REFUSES.get(type);
    }

    static boolean isFixedSize(List<?> list) {
        if (REFUSES.get(list.getClass())) {
            return true;
        }
        try {
            list.remove(FIXED_PROBE);
            return false;
        } catch (UnsupportedOperationException e) {
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static @Nullable String findNamespaceOf(@Nullable Object key) {
        return ClassKinds.findNamespaceOf(key, Game.ID);
    }

    static @Nullable Object withStandIns(String mod, Object item) {
        try {
            List<FieldSlots.Slot> fields = Fields.getRecordParts(item.getClass());
            Class<?>[] types = new Class<?>[fields.size()];
            @Nullable Object[] parts = new @Nullable Object[fields.size()];
            for (int index = 0; index < fields.size(); index++) {
                types[index] = fields.get(index).getType();
                Object part = fields.get(index).get(item);
                if (part != null && !ValueOwners.isPlain(part)
                        && (ValueOwners.isOwnedBy(mod, part) || ValueOwners.forwardsTo(mod, part))) {
                    if (!StandIns.fits(types[index])) {
                        return null;
                    }
                    part = StandIns.of(types[index]);
                }
                parts[index] = part;
            }
            Constructor<?> canonical = item.getClass().getDeclaredConstructor(types);
            canonical.setAccessible(true);
            return canonical.newInstance(parts);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    public static @Nullable Object read(FieldSlots.Slot field, @Nullable Object holder) {
        try {
            return field.get(holder);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    static void readChanging(Object value, Consumer<Object> read, Predicate<String> isNew, List<String> mods) {
        Set<String> writers = null;
        for (int attempt = 1; ; attempt++) {
            try {
                read.accept(value);
                return;
            } catch (LinkageError e) {
                if (isNew.test(value.getClass().getName())) {
                    LOGGER.info("[Hotwire] {} cannot be read ({}); the removal passes it by",
                            value.getClass().getName(), e.toString());
                }
                return;
            } catch (ConcurrentModificationException | IndexOutOfBoundsException | NoSuchElementException e) {
                if (writers == null) {
                    writers = new LinkedHashSet<>();
                }
                addWriters(value.getClass().getName(), writers);

                if (attempt == BROKEN_READS && writers.isEmpty()) {
                    if (isNew.test(value.getClass().getName())) {
                        LOGGER.info("[Hotwire] {} throws at every read with nothing changing it ({}); the removal"
                                + " passes it by", value.getClass().getName(), e.toString());
                    }
                    return;
                }
                if (attempt == CHANGED_READS) {
                    LOGGER.warn("[Hotwire] {} changed under the removal {} times; what it holds of {} stays; the"
                            + " threads seen in its code: {}", value.getClass().getName(), CHANGED_READS, mods,
                            writers);
                    return;
                }
                try {
                    Thread.sleep(1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } catch (RuntimeException e) {
                StackTraceElement[] frames = e.getStackTrace();
                if (frames.length == 0 || frames[0].getClassName().startsWith("dev.moon.hotwire.")) {
                    throw e;
                }
                if (isNew.test(value.getClass().getName())) {
                    LOGGER.info("[Hotwire] {} threw as it was read ({}); the removal passes it by",
                            value.getClass().getName(), e.toString());
                }
                return;
            }
        }
    }

    private static void addWriters(String collection, Set<String> writers) {
        Thread.getAllStackTraces().forEach((thread, frames) -> {
            if (thread.equals(Thread.currentThread())
                    || Arrays.stream(frames).noneMatch(frame -> frame.getClassName().equals(collection))) {
                return;
            }
            String caller = Arrays.stream(frames).filter(frame -> !frame.getClassName().startsWith("java."))
                    .limit(4).map(StackTraceElement::toString).toList().toString();
            writers.add(thread.getName() + " at " + caller);
        });
    }

    static Set<Object> findModelSets() {
        Object manager = Games.getNow().getModelManager();
        Set<Object> sets = Collections.newSetFromMap(new IdentityHashMap<>());
        for (FieldSlots.Slot field : Fields.getReferenceFields(manager.getClass(), false)) {
            Object value = read(field, manager);
            if (value != null && GameNames.isMinecraft(value.getClass().getName())
                    && value.getClass().getSimpleName().contains("Model")) {
                sets.add(value);
            }
        }
        return sets;
    }

    public static boolean isGameObject(Object value) {
        String name = value.getClass().getName();
        return !(value instanceof Collection<?>) && !(value instanceof Map<?, ?>) && !(value instanceof Object[])
                && GameNames.isGame(name);
    }
}
