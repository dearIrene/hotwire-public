package dev.moon.hotwire.redefine;

import dev.moon.hotwire.config.Flags;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ReplacedStatics {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReplacedStatics.class);

    private static final int SETTING_UP = 0;
    private static final int SET_UP = 1;
    private static final int GAVE_UP = 2;
    private static volatile Consumer<IdentityHashMap<Object, Object>> swap = replaced -> { };

    private static volatile Consumer<IdentityHashMap<Object, Object>> follow = replaced -> { };

    public interface KeptAsk {
        Set<Field> find(Set<Field> tables, Map<String, byte[]> mixed);
    }

    public interface ReadAhead {
        void read(Set<Field> remade, Set<String> rebuilt);
    }

    private static volatile KeptAsk findKept = (tables, mixed) -> Set.of();
    private static volatile ReadAhead readAhead = (remade, rebuilt) -> { };

    private static volatile Set<Field> kept = Set.of();
    private static final Set<Object> UNCOPIED = Collections.synchronizedSet(
            Collections.newSetFromMap(new IdentityHashMap<>()));

    private record Change(Field field, Object old, Object made, Map<Field, Object> state,
            IdentityHashMap<Object, Object> parts, InitHookReplay.StaticWriter writer, Set<String> mods) {
    }

    public record StaticWrite(Field field, Object old, Object made) {
    }

    private record Undo(Set<String> mods, List<Runnable> steps) {
    }

    private static final List<Change> CHANGES = new ArrayList<>();
    private static final List<StaticWrite> UNFOLLOWED = new ArrayList<>();
    private static final List<Undo> UNDOS = new ArrayList<>();

    private static final ThreadLocal<@Nullable IdentityHashMap<Object, Object>> BATCH = new ThreadLocal<>();
    private static Set<String> goingOff = Set.of();
    private static Set<String> onAfterSwitch = Set.of();

    private ReplacedStatics() {
    }

    public static void swapWith(Consumer<IdentityHashMap<Object, Object>> by) {
        swap = by;
    }

    public static void followWith(Consumer<IdentityHashMap<Object, Object>> by) {
        follow = by;
    }

    public static void findKeptWith(KeptAsk by) {
        findKept = by;
    }

    public static void readAheadWith(ReadAhead by) {
        readAhead = by;
    }

    public static void readAhead() {
        readAhead.read(Set.of(), Set.of());
    }

    public static void findKept(Map<Class<?>, InitHookReplay.Due> hooked, Map<String, byte[]> mixed,
            Set<String> onAfter) {
        Set<Field> due = new HashSet<>();

        Set<Field> inPlace = new HashSet<>();
        hooked.forEach((type, hooks) -> {
            for (Field field : hooks.statics().isEmpty() ? new Field[0] : listFields(type)) {
                if (Modifier.isStatic(field.getModifiers()) && hooks.statics().containsKey(field.getName())) {
                    due.add(field);
                }
            }
        });
        Set<Field> remade = new HashSet<>();
        synchronized (ReplacedStatics.class) {
            remade.addAll(goingOff.isEmpty() ? Set.of() : due);
            CHANGES.stream().filter(change -> onAfter.containsAll(change.mods()))
                    .forEach(change -> {
                        due.add(change.field());
                        inPlace.addAll(change.state().isEmpty() ? Set.of() : Set.of(change.field()));
                    });
        }
        Set<Field> tables = new HashSet<>(due);
        tables.removeIf(field -> !KeptStatics.isTable(field.getType()) || inPlace.contains(field));
        if (!tables.isEmpty()) {
            findKept(tables, mixed);
        }
        if (!kept.containsAll(due)) {
            remade.removeAll(kept);
            readAhead.read(remade, mixed.keySet());
        }
    }

    private static void findKept(Set<Field> tables, Map<String, byte[]> mixed) {
        long began = System.nanoTime();
        Set<Field> found = findKept.find(tables, mixed);
        LOGGER.info("[Hotwire] of {} statics to be made again or put back, these are read where they are and have no"
                + " copy to look for: {} ({} ms)", tables.size(), found.stream()
                .map(field -> field.getDeclaringClass().getName() + "." + field.getName()).sorted().toList(),
                (System.nanoTime() - began) / 1_000_000);

        kept = Flags.VERIFY_STATICS ? Set.of() : Set.copyOf(found);
    }

    static void follow(IdentityHashMap<Object, Object> replaced) {
        if (!replaced.isEmpty()) {
            follow.accept(replaced);
        }
    }

    public static synchronized void beginSwitch(Collection<String> switched, Collection<String> onAfter) {
        Set<String> off = new HashSet<>();
        for (String id : switched) {
            if (!onAfter.contains(id)) {
                off.add(id);
            }
        }
        goingOff = Set.copyOf(off);
        onAfterSwitch = Set.copyOf(onAfter);
        kept = Set.of();
    }

    static synchronized boolean isOnAfterSwitch(String mod) {
        return !goingOff.contains(mod) && (onAfterSwitch.contains(mod) || !Tripwire.isWatched(mod));
    }

    static synchronized void noteWritten(Field field, Object old, Object made, InitHookReplay.StaticWriter writer) {
        note(new Change(field, old, made, Map.of(), new IdentityHashMap<>(), writer, goingOff));
        if (kept.contains(field)) {
            UNCOPIED.add(old);
        } else if (!goingOff.isEmpty()) {
            UNFOLLOWED.add(new StaticWrite(field, old, made));
        }
    }

    public static synchronized List<StaticWrite> takeWritten() {
        List<StaticWrite> written = List.copyOf(UNFOLLOWED);
        UNFOLLOWED.clear();
        return written;
    }

    static Field[] listFields(Class<?> type) {
        try {
            return type.getDeclaredFields();
        } catch (LinkageError e) {
            LOGGER.info("[Hotwire] the fields of {} cannot be listed: {}", type.getName(), e.toString());
            return new Field[0];
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static synchronized boolean isGoingBack(Field field, Object now) {
        return CHANGES.stream().anyMatch(change -> change.field().equals(field) && change.made() == now
                && onAfterSwitch.containsAll(change.mods()));
    }

    public static synchronized void noteUndo(Set<String> mods, List<Runnable> steps) {
        UNDOS.add(new Undo(Set.copyOf(mods), List.copyOf(steps)));
    }

    static synchronized void noteInPlace(Field field, Object holder, Map<Field, Object> before,
            IdentityHashMap<Object, Object> parts) {
        Map<Field, Object> fields = Collections.unmodifiableMap(new LinkedHashMap<>(before));
        note(new Change(field, holder, holder, fields, new IdentityHashMap<>(parts), (one, value) -> { }, goingOff));
    }

    private static void note(Change change) {
        if (change.mods().isEmpty()) {
            return;
        }
        for (Change one : CHANGES) {
            if (one.field().equals(change.field())) {
                return;
            }
        }
        CHANGES.add(change);
    }

    @SuppressWarnings("ReferenceEquality")
    public static synchronized void putBackFor(Collection<String> onAfter) {
        UNDOS.removeIf(undo -> {
            if (!onAfter.containsAll(undo.mods())) {
                return false;
            }
            undo.steps().forEach(Runnable::run);
            return true;
        });
        IdentityHashMap<Object, Object> back = new IdentityHashMap<>();
        CHANGES.removeIf(change -> {
            if (!onAfter.containsAll(change.mods())) {
                return false;
            }
            try {
                Object now = change.field().get(null);
                if (now != change.made()) {
                    LOGGER.info("[Hotwire] {}.{} changed since {} went off; it stays as it is",
                            change.field().getDeclaringClass().getName(), change.field().getName(), change.mods());
                } else if (!change.state().isEmpty()) {
                    for (Map.Entry<Field, Object> part : change.state().entrySet()) {
                        FinalWrites.write(part.getKey(), change.old(), part.getValue());
                    }

                    change.parts().forEach((was, part) -> back.put(part, was));
                } else {
                    change.writer().write(change.field(), change.old());
                    back.put(change.made(), change.old());
                    if (kept.contains(change.field())) {
                        UNCOPIED.add(change.made());
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.warn("[Hotwire] {}.{} could not go back to what it held before {} went off: {}",
                        change.field().getDeclaringClass().getName(), change.field().getName(), change.mods(),
                        e.toString());
            }
            return true;
        });
        swap(back);
    }

    static void swap(IdentityHashMap<Object, Object> replaced) {
        IdentityHashMap<Object, Object> pending = BATCH.get();
        if (pending != null) {
            pending.putAll(replaced);
        } else if (!replaced.isEmpty()) {
            IdentityHashMap<Object, Object> copied = new IdentityHashMap<>(replaced);
            replaced.keySet().stream().filter(UNCOPIED::contains).forEach(copied::remove);
            UNCOPIED.clear();
            if (!copied.isEmpty()) {
                swap.accept(copied);
            }
            follow.accept(replaced);
        }
    }

    public static void runInOneWalk(Consumer<Runnable> onGameThread, Runnable remaking) {
        IdentityHashMap<Object, Object> pending = new IdentityHashMap<>();

        AtomicInteger turn = new AtomicInteger(SETTING_UP);
        onGameThread.accept(() -> {
            BATCH.set(pending);
            try {
                remaking.run();
            } finally {
                BATCH.remove();
                if (!turn.compareAndSet(SETTING_UP, SET_UP)) {
                    swap(pending);
                }
            }
        });
        if (!turn.compareAndSet(SETTING_UP, GAVE_UP)) {
            try {
                swap(pending);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.error("[Hotwire] the copies of the statics made again could not all take the new ones", e);
            }
        }
    }
}
