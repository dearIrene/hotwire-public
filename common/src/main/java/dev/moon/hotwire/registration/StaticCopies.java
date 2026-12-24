package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.FinalWrites;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InaccessibleObjectException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StaticCopies {
    private static final Logger LOGGER = LoggerFactory.getLogger(StaticCopies.class);

    private static final int STEPS = 2;
    private static final int MOST = 100_000;
    private static final int NETWORK_STEPS = 8;
    private static final int MOST_STEPS_DOWN = 16;

    private static final int MOST_OBJECTS = 5000;

    private StaticCopies() {
    }

    public static void swap(IdentityHashMap<Object, Object> replaced) {
        Instrumentation reader = JvmAccess.findCurrent();
        if (reader == null) {
            return;
        }
        long began = System.nanoTime();
        Class<?>[] types = LoadedClassList.of(reader);

        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Predicate<Class<?>> ofNetwork = type -> type.getName().startsWith("net.minecraft.network.")
                || (type.getName().startsWith("net.minecraft.class_") && ClassKinds.isClass(type, Game.NETWORK));
        CopyHolders holders = new CopyHolders(replaced.keySet());
        Swaps swaps = new Swaps(replaced, StaticCopies::isFollowed, null, null);
        int swapped = walk(types, swaps, NETWORK_STEPS, ofNetwork, seen, holders);
        long network = System.nanoTime();
        swapped += walk(types, swaps, STEPS, ofNetwork.negate().and(type -> isWalked(type.getName())), seen, holders);
        LOGGER.info("[Hotwire] {} copies of statics made again took the new ones ({} ms, {} of it the network's; {}"
                + " objects at the last step left unread by their type)", swapped,
                (System.nanoTime() - began) / 1_000_000, (network - began) / 1_000_000, holders.left);
    }

    public static void readAhead() {
        Instrumentation reader = JvmAccess.findCurrent();
        if (reader == null) {
            return;
        }
        long began = System.nanoTime();
        for (Class<?> type : LoadedClassList.of(reader)) {
            if (hasStatics(type) && isWalked(type.getName())) {
                Fields.getReferenceFields(type, true).forEach(FieldSlots.Slot::prepareHandle);
            }
        }
        Fields.endPreload();
        LOGGER.info("[Hotwire] copies: the classes' statics made readable before the hold in {} ms",
                (System.nanoTime() - began) / 1_000_000);
    }

    private static boolean hasStatics(Class<?> type) {
        return !type.isArray() && !type.isPrimitive() && !type.isHidden();
    }

    static List<Runnable> swapUnder(Collection<Class<?>> holders, IdentityHashMap<Object, Object> replaced,
            StaticRecomputer.Writer writer) {
        List<Runnable> undo = new ArrayList<>();
        Swaps swaps = new Swaps(replaced, StaticCopies::isEnteredUnder, writer, undo);
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.addAll(replaced.values());
        for (Class<?> holder : holders) {
            List<Object> step = new ArrayList<>();
            swaps.swapFields(holder, null, step);
            int most = seen.size() + MOST_OBJECTS;
            for (int depth = 0; depth < MOST_STEPS_DOWN && !step.isEmpty() && seen.size() < most; depth++) {
                List<Object> next = new ArrayList<>();
                for (Object one : step) {
                    if (seen.add(one)) {
                        try {
                            swaps.swapInside(one, next);
                        } catch (ConcurrentModificationException | UnsupportedOperationException e) {
                        }
                    }
                }
                step = next;
            }
        }
        return undo;
    }

    private static final class CopyHolders {
        private final Set<Class<?>> old = new HashSet<>();
        private final Map<Class<?>, Boolean> answers = new HashMap<>();
        private int left;

        private CopyHolders(Set<Object> replaced) {
            replaced.forEach(one -> this.old.add(one.getClass()));
        }

        private boolean canHold(Object one) {
            boolean can;
            if (one instanceof Object[] array) {
                can = this.takes(array.getClass().getComponentType());
            } else if (one instanceof List<?> || one instanceof Map<?, ?>) {
                can = true;
            } else if (one instanceof Collection<?>) {
                can = false;
            } else {
                can = this.answers.computeIfAbsent(one.getClass(), type -> Fields.getReferenceFields(type, false)
                        .stream().anyMatch(slot -> this.takes(slot.getType())));
            }
            if (!can) {
                this.left++;
            }
            return can;
        }

        private boolean takes(Class<?> type) {
            for (Class<?> made : this.old) {
                if (type.isAssignableFrom(made)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static int walk(Class<?>[] types, Swaps swaps, int steps, Predicate<Class<?>> walked, Set<Object> seen,
            CopyHolders holders) {
        int most = seen.size() + MOST;
        long began = System.nanoTime();
        Deque<Object> step = new ArrayDeque<>();
        int swapped = 0;
        int count = 0;
        for (Class<?> type : types) {
            if (!hasStatics(type) || !walked.test(type)) {
                continue;
            }
            swapped += swaps.swapFields(type, null, step);
            drawHoldFrame(++count);
        }
        long read = System.nanoTime();
        LOGGER.info("[Hotwire] copies: the statics of {} classes read in {} ms, {} objects to go through", count,
                (read - began) / 1_000_000, step.size());
        for (int depth = 0; depth < steps && !step.isEmpty() && seen.size() < most; depth++) {
            boolean last = depth == steps - 1;
            long stepBegan = System.nanoTime();
            int stepSize = step.size();
            Deque<Object> next = new ArrayDeque<>();
            while (!step.isEmpty() && seen.size() < most) {
                Object one = step.poll();
                if (!last || holders.canHold(one)) {
                    swapped += swapIn(swaps, one, seen, last ? null : next);
                }
                drawHoldFrame(++count);
            }
            step = next;
            LOGGER.info("[Hotwire] copies: step {} went through {} objects in {} ms", depth, stepSize,
                    (System.nanoTime() - stepBegan) / 1_000_000);
        }
        return swapped;
    }

    public static void drawHoldFrame(int walked) {
        if ((walked & 255) == 0) {
            Games.getNow().drawHoldFrame();
        }
    }

    private static int swapIn(Swaps swaps, Object one, Set<Object> seen, @Nullable Deque<Object> next) {
        try {
            return seen.add(one) ? swaps.swapInside(one, next) : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private record Swaps(IdentityHashMap<Object, Object> replaced, Predicate<Object> entered,
            StaticRecomputer.@Nullable Writer writer, @Nullable List<Runnable> undo) {
        private int swapInside(Object one, @Nullable Collection<Object> next) {
            if (one instanceof Object[] array) {
                return this.swapArray(array, next);
            } else if (one instanceof List<?> list && isJdk(one)) {
                return this.swapList(list, next);
            } else if (one instanceof Map<?, ?> map && isJdk(one)) {
                return this.swapMap(map, next);
            } else if (one instanceof Collection<?> items && isJdk(one)) {
                items.forEach(item -> this.follow(item, next));
                return 0;
            }
            return this.swapFields(one.getClass(), one, next);
        }

        @SuppressWarnings("ReferenceEquality")
        private int swapFields(Class<?> type, @Nullable Object holder, @Nullable Collection<Object> next) {
            int swapped = 0;
            for (FieldSlots.Slot slot : Fields.getReferenceFields(type, holder == null)) {
                Object value;
                try {
                    value = slot.get(holder);
                } catch (IllegalAccessException | InaccessibleObjectException | SecurityException e) {
                    continue;
                }
                Object made = value == null ? null : this.replaced.get(value);
                if (made == null) {
                    this.follow(value, next);
                } else if (slot.getType().isInstance(made) && this.write(slot, holder, made)) {
                    swapped++;
                    StaticRecomputer.Writer writer = this.writer;
                    if (this.undo != null && writer != null) {
                        this.undo.add(() -> {
                            try {
                                if (slot.get(holder) == made) {
                                    writer.write(slot, holder, value);
                                }
                            } catch (IllegalAccessException | RuntimeException e) {
                                LOGGER.warn("[Hotwire] {}.{} could not go back: {}",
                                        slot.getDeclaringClass().getName(), slot.getName(), e.toString());
                            }
                        });
                    }
                }
            }
            return swapped;
        }

        @SuppressWarnings("ReferenceEquality")
        private int swapArray(Object[] array, @Nullable Collection<Object> next) {
            int swapped = 0;
            for (int at = 0; at < array.length; at++) {
                Object old = array[at];
                Object made = old == null ? null : this.replaced.get(old);
                if (made == null) {
                    this.follow(old, next);
                    continue;
                }
                if (!array.getClass().getComponentType().isInstance(made)) {
                    continue;
                }
                array[at] = made;
                swapped++;
                if (this.undo != null) {
                    int index = at;
                    this.undo.add(() -> {
                        if (array[index] == made) {
                            array[index] = old;
                        }
                    });
                }
            }
            return swapped;
        }

        @SuppressWarnings({"unchecked", "ReferenceEquality"})
        private int swapList(List<?> list, @Nullable Collection<Object> next) {
            List<Runnable> back = this.undo;
            if (back == null) {
                int swapped = swapInList(list, this.replaced);
                if (next != null) {
                    list.forEach(item -> this.follow(item, next));
                }
                return swapped;
            }
            List<Object> items = (List<Object>) list;
            int swapped = 0;
            for (int at = 0; at < items.size(); at++) {
                Object old = items.get(at);
                Object made = old == null ? null : this.replaced.get(old);
                if (made == null) {
                    this.follow(old, next);
                    continue;
                }
                items.set(at, made);
                swapped++;
                int index = at;
                back.add(() -> {
                    if (index < items.size() && items.get(index) == made) {
                        items.set(index, old);
                    }
                });
            }
            return swapped;
        }

        @SuppressWarnings({"unchecked", "ReferenceEquality"})
        private int swapMap(Map<?, ?> map, @Nullable Collection<Object> next) {
            int swapped = 0;
            try {
                for (Map.Entry<Object, Object> entry : ((Map<Object, Object>) map).entrySet()) {
                    Object old = entry.getValue();
                    Object made = old == null ? null : this.replaced.get(old);
                    if (made == null) {
                        this.follow(old, next);
                    } else {
                        entry.setValue(made);
                        swapped++;
                        if (this.undo != null) {
                            this.undo.add(() -> {
                                if (entry.getValue() == made) {
                                    entry.setValue(old);
                                }
                            });
                        }
                    }
                    this.follow(entry.getKey(), next);
                }
            } catch (UnsupportedOperationException | IllegalStateException | ConcurrentModificationException e) {
            }
            return swapped;
        }

        private boolean write(FieldSlots.Slot slot, @Nullable Object holder, Object value) {
            StaticRecomputer.Writer by = this.writer;
            if (by == null) {
                return writeSlot(slot, holder, value);
            }
            try {
                by.write(slot, holder, value);
                return true;
            } catch (IllegalAccessException | RuntimeException e) {
                LOGGER.warn("[Hotwire] {}.{} keeps a static's old value: {}", slot.getDeclaringClass().getName(),
                        slot.getName(), e.toString());
                return false;
            }
        }

        private void follow(@Nullable Object value, @Nullable Collection<Object> next) {
            if (next != null && value != null && this.entered.test(value)) {
                next.add(value);
            }
        }
    }

    private static final ClassMemo<Boolean> WALKED_KIND = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return !ClassKinds.isClass(type, Game.NOT_ENTERED) && !Thread.class.isAssignableFrom(type)
                    && type != Class.class && !ClassLoader.class.isAssignableFrom(type) && isWalked(type.getName());
        }
    };
    private static final ClassMemo<Boolean> FOLLOWED = new ClassMemo<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type)) {
                return type.getName().startsWith("java.util.");
            }
            return WALKED_KIND.get(type);
        }
    };

    private static boolean isFollowed(Object value) {
        return value instanceof Object[] || FOLLOWED.get(value.getClass());
    }

    private static boolean isEnteredUnder(Object value) {
        return !(value instanceof String) && !(value instanceof Number) && !(value instanceof Enum<?>)
                && (value instanceof Object[] || (value instanceof Collection<?> && isJdk(value))
                || (value instanceof Map<?, ?> && isJdk(value)) || WALKED_KIND.get(value.getClass()));
    }

    private static boolean isJdk(Object value) {
        return value.getClass().getName().startsWith("java.");
    }

    static boolean isWalked(String name) {
        return !name.startsWith("java.") && !name.startsWith("jdk.") && !name.startsWith("sun.")
                && !name.startsWith("com.sun.") && !name.startsWith("io.netty.") && !name.startsWith("org.lwjgl.")
                && !name.startsWith("dev.moon.hotwire.") && !name.startsWith("org.objectweb.")
                && !name.startsWith("org.spongepowered.");
    }

    @SuppressWarnings("unchecked")
    public static int swapInList(List<?> list, IdentityHashMap<Object, Object> replaced) {
        int found = 0;
        try {
            for (int at = 0; at < list.size(); at++) {
                Object made = list.get(at) == null ? null : replaced.get(list.get(at));
                if (made != null) {
                    ((List<Object>) list).set(at, made);
                    found++;
                }
            }
        } catch (UnsupportedOperationException | IndexOutOfBoundsException | IllegalStateException fixed) {
            return found;
        }
        return found;
    }

    public static boolean writeSlot(FieldSlots.Slot slot, @Nullable Object holder, Object value) {
        try {
            FinalWrites.write(slot.asField(), holder, value);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {}.{} keeps a static's old value: {}", slot.getDeclaringClass().getName(),
                    slot.getName(), e.toString());
            return false;
        }
    }
}
