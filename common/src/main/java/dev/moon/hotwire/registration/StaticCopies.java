package dev.moon.hotwire.registration;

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

        List<Class<?>> network = new ArrayList<>();
        List<Class<?>> others = new ArrayList<>();
        for (Class<?> type : LoadedClassList.of(reader)) {
            if (hasStatics(type)) {
                String name = type.getName();

                if (name.startsWith("net.minecraft.network.")
                        || (name.startsWith("net.minecraft.class_") && ClassKinds.isClass(type, Game.NETWORK))) {
                    network.add(type);
                } else if (isWalked(name)) {
                    others.add(type);
                }
            }
        }

        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Swaps swaps = new Swaps(replaced, StaticCopies::isFollowed, null, null);
        walk(network, swaps, NETWORK_STEPS, seen);
        long networkEnded = System.nanoTime();
        walk(others, swaps, STEPS, seen);
        LOGGER.info("[Hotwire] {} copies of statics made again took the new ones ({} ms, {} of it the network's)",
                swaps.swapped, (System.nanoTime() - began) / 1_000_000, (networkEnded - began) / 1_000_000);
    }

    public static void readAhead() {
        swap(new IdentityHashMap<>());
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
            swaps.swapStatics(holder, step);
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

    private static void walk(List<Class<?>> types, Swaps swaps, int steps, Set<Object> seen) {
        int most = seen.size() + MOST;
        long began = System.nanoTime();
        Deque<Object> step = new ArrayDeque<>();
        int count = 0;
        swaps.lastNext = steps == 1;
        for (Class<?> type : types) {
            swaps.swapStatics(type, step);
            swaps.drawHoldFrame(++count);
        }
        long read = System.nanoTime();
        LOGGER.info("[Hotwire] copies: the statics of {} classes read in {} ms, {} objects to go through", count,
                (read - began) / 1_000_000, step.size());
        for (int depth = 0; depth < steps && !step.isEmpty() && seen.size() < most; depth++) {
            swaps.lastNext = depth == steps - 2;
            long stepBegan = System.nanoTime();
            int stepSize = step.size();
            Deque<Object> next = new ArrayDeque<>();
            while (!step.isEmpty() && seen.size() < most) {
                Object one = step.poll();
                try {
                    if (seen.add(one)) {
                        swaps.swapInside(one, depth == steps - 1 ? null : next);
                    }
                } catch (RuntimeException e) {
                }
                swaps.drawHoldFrame(++count);
            }
            LOGGER.info("[Hotwire] copies: step {} went through {} objects in {} ms, {} left at its bound", depth,
                    stepSize - step.size(), (System.nanoTime() - stepBegan) / 1_000_000, step.size());
            step = next;
        }
    }

    public static void drawHoldFrame(int walked) {
        if ((walked & 255) == 0) {
            Games.getNow().drawHoldFrame();
        }
    }

    private static final class Swaps {
        private record Kind(boolean old, boolean entered, boolean holds, List<FieldSlots.Slot> taking) {
        }

        private final IdentityHashMap<Object, Object> replaced;
        private final Predicate<Class<?>> entered;
        private final StaticRecomputer.@Nullable Writer writer;
        private final @Nullable List<Runnable> undo;
        private final Set<Class<?>> old = new HashSet<>();
        private final Map<Class<?>, Kind> kinds = new HashMap<>();

        private boolean lastNext;
        private int swapped;

        private Swaps(IdentityHashMap<Object, Object> replaced, Predicate<Class<?>> entered,
                StaticRecomputer.@Nullable Writer writer, @Nullable List<Runnable> undo) {
            this.replaced = replaced;
            this.entered = entered;
            this.writer = writer;
            this.undo = undo;
            replaced.keySet().forEach(one -> this.old.add(one.getClass()));
        }

        private void drawHoldFrame(int walked) {
            if (!this.old.isEmpty()) {
                StaticCopies.drawHoldFrame(walked);
            }
        }

        private Kind getKind(Class<?> type) {
            Kind known = this.kinds.get(type);
            return known != null ? known : this.addKind(type);
        }

        private Kind addKind(Class<?> type) {
            boolean array = Object[].class.isAssignableFrom(type);
            boolean written = List.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type);
            boolean table = array || ((written || Collection.class.isAssignableFrom(type)) && isJdk(type));
            boolean goesIn = this.entered.test(type);
            List<FieldSlots.Slot> fields = goesIn && !table ? Fields.getReferenceFields(type, false) : List.of();
            Kind kind = new Kind(this.old.contains(type), goesIn && (table || !fields.isEmpty()),
                    goesIn && table && (array ? this.takesOld(type.getComponentType()) : written),
                    fields.stream().filter(slot -> this.takesOld(slot.getType())).toList());
            this.kinds.put(type, kind);
            return kind;
        }

        private boolean takesOld(Class<?> type) {
            return this.old.stream().anyMatch(type::isAssignableFrom);
        }

        private @Nullable Object findMade(@Nullable Object value, @Nullable Collection<Object> next) {
            if (value == null) {
                return null;
            }

            if (next == null) {
                return this.old.contains(value.getClass()) ? this.replaced.get(value) : null;
            }
            Kind kind = this.getKind(value.getClass());
            Object made = kind.old() ? this.replaced.get(value) : null;
            if (made == null) {
                this.enter(value, kind, next);
            }
            return made;
        }

        private void follow(@Nullable Object value, @Nullable Collection<Object> next) {
            if (next != null && value != null) {
                this.enter(value, this.getKind(value.getClass()), next);
            }
        }

        private void enter(Object value, Kind kind, Collection<Object> next) {
            if (this.lastNext ? kind.holds() : kind.entered()) {
                next.add(value);
            } else if (this.lastNext) {
                for (FieldSlots.Slot slot : kind.taking()) {
                    this.swapIn(slot, value, null);
                }
            }
        }

        private void swapIn(FieldSlots.Slot slot, Object holder, @Nullable Collection<Object> next) {
            try {
                Object value = slot.get(holder);
                Object made = this.findMade(value, next);
                if (made != null) {
                    this.swapField(slot, holder, value, made);
                }
            } catch (IllegalAccessException | InaccessibleObjectException | SecurityException e) {
            }
        }

        @SuppressWarnings("unchecked")
        private void swapInside(Object one, @Nullable Collection<Object> next) {
            if (one instanceof Object[] array) {
                this.swapArray(array, next);
            } else if (one instanceof List<?> list && isJdk(one.getClass())) {
                this.swapList((List<Object>) list, next);
            } else if (one instanceof Map<?, ?> map && isJdk(one.getClass())) {
                this.swapMap((Map<Object, Object>) map, next);
            } else if (one instanceof Collection<?> items && isJdk(one.getClass())) {
                items.forEach(item -> this.follow(item, next));
            } else {
                for (FieldSlots.Slot slot : Fields.getReferenceFields(one.getClass(), false)) {
                    this.swapIn(slot, one, next);
                }
            }
        }

        private void swapStatics(Class<?> type, Collection<Object> next) {
            Fields.forEachStatic(type, (owner, at, value) -> {
                Object made = this.findMade(value, next);
                FieldSlots.Slot slot = made == null || !FieldSlots.isSetUp(owner) ? null : Fields.findStatic(owner, at);
                if (made != null && slot != null) {
                    this.swapField(slot, null, value, made);
                }
            });
        }

        @SuppressWarnings("ReferenceEquality")
        private void swapField(FieldSlots.Slot slot, @Nullable Object holder, @Nullable Object value,
                Object made) {
            if (!slot.getType().isInstance(made) || !this.write(slot, holder, made)) {
                return;
            }
            StaticRecomputer.Writer by = this.writer;
            this.noteSwapped(() -> {
                try {
                    if (by != null && slot.get(holder) == made) {
                        by.write(slot, holder, value);
                    }
                } catch (IllegalAccessException | RuntimeException e) {
                    LOGGER.warn("[Hotwire] {}.{} could not go back: {}", slot.getDeclaringClass().getName(),
                            slot.getName(), e.toString());
                }
            });
        }

        private void noteSwapped(Runnable back) {
            this.swapped++;
            if (this.undo != null) {
                this.undo.add(back);
            }
        }

        @SuppressWarnings("ReferenceEquality")
        private void swapArray(Object[] array, @Nullable Collection<Object> next) {
            for (int at = 0; at < array.length; at++) {
                Object old = array[at];
                Object made = this.findMade(old, next);
                if (made != null && array.getClass().getComponentType().isInstance(made)) {
                    array[at] = made;
                    int index = at;
                    this.noteSwapped(() -> {
                        if (array[index] == made) {
                            array[index] = old;
                        }
                    });
                }
            }
        }

        @SuppressWarnings("ReferenceEquality")
        private void swapList(List<Object> list, @Nullable Collection<Object> next) {
            for (int at = 0; at < list.size(); at++) {
                Object old = list.get(at);
                Object made = this.findMade(old, next);
                if (made == null) {
                    continue;
                }
                try {
                    list.set(at, made);
                } catch (UnsupportedOperationException e) {
                    if (this.undo != null) {
                        throw e;
                    }
                    this.follow(old, next);
                    continue;
                }
                int index = at;
                this.noteSwapped(() -> {
                    if (index < list.size() && list.get(index) == made) {
                        list.set(index, old);
                    }
                });
                if (this.undo == null) {
                    this.follow(made, next);
                }
            }
        }

        @SuppressWarnings("ReferenceEquality")
        private void swapMap(Map<Object, Object> map, @Nullable Collection<Object> next) {
            try {
                for (Map.Entry<Object, Object> entry : map.entrySet()) {
                    Object old = entry.getValue();
                    Object made = this.findMade(old, next);
                    if (made != null) {
                        entry.setValue(made);
                        this.noteSwapped(() -> {
                            if (entry.getValue() == made) {
                                entry.setValue(old);
                            }
                        });
                    }
                    this.follow(entry.getKey(), next);
                }
            } catch (UnsupportedOperationException | IllegalStateException | ConcurrentModificationException e) {
            }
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
    }

    private static boolean isWalkedKind(Class<?> type) {
        return !ClassKinds.isClass(type, Game.NOT_ENTERED) && !Thread.class.isAssignableFrom(type)
                && type != Class.class && !ClassLoader.class.isAssignableFrom(type) && isWalked(type.getName());
    }

    private static boolean isFollowed(Class<?> type) {
        return Object[].class.isAssignableFrom(type)
                || ((Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type))
                        ? type.getName().startsWith("java.util.") : isWalkedKind(type));
    }

    private static boolean isEnteredUnder(Class<?> type) {
        return type != String.class && !Number.class.isAssignableFrom(type) && !Enum.class.isAssignableFrom(type)
                && (Object[].class.isAssignableFrom(type)
                || ((Collection.class.isAssignableFrom(type) || Map.class.isAssignableFrom(type))
                && isJdk(type)) || isWalkedKind(type));
    }

    private static boolean isJdk(Class<?> type) {
        return type.getName().startsWith("java.");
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
