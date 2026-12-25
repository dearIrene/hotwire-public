package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CopiedEvents {
    private static final Logger LOGGER = LoggerFactory.getLogger(CopiedEvents.class);

    private static final ClassMemo<Boolean> SHAPED = new ClassMemo<>(true) {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return isShaped(type);
        }
    };
    private static final ClassMemo<@Nullable Shape> SHAPES = new ClassMemo<>() {
        @Override
        protected @Nullable Shape computeValue(Class<?> type) {
            return findShape(type);
        }
    };
    private static final ClassMemo<@Nullable Field> ARRAYS = new ClassMemo<>() {
        @Override
        protected @Nullable Field computeValue(Class<?> type) {
            return findOnly(type, Object[].class);
        }
    };
    private CopiedEvents() {
    }

    private record Shape(Field lock, Field factory, Field sorted, Method rebuild) {
    }

    static boolean note(Object holder) {
        if (!SHAPED.get(holder.getClass())) {
            return false;
        }
        GameRegistrations.getJournal().getCopiedEvents().add(holder);
        return true;
    }

    static boolean isOne(Class<?> type) {
        return SHAPED.get(type);
    }

    static boolean isShaped(Class<?> type) {
        int function = 0;
        int lock = 0;
        int array = 0;
        int map = 0;
        int list = 0;
        try {
            for (FieldSlots.Slot field : Fields.getReferenceFields(type, false)) {
                if (field.getDeclaringClass() != type) {
                    continue;
                }
                Class<?> kind = field.getType();
                if (kind == Function.class) {
                    function++;
                } else if (kind == Object.class) {
                    lock++;
                } else if (kind == Object[].class) {
                    array++;
                } else if (kind == Map.class) {
                    map++;
                } else if (kind == List.class) {
                    list++;
                } else {
                    return false;
                }
            }
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
        return function == 1 && lock == 1 && array == 1 && map == 1 && list == 1;
    }

    public static void takeOut(Collection<String> mods) {
        List<Object> events = List.copyOf(GameRegistrations.getJournal().getCopiedEvents());
        int count = 0;
        int touched = 0;
        for (Object event : events) {
            Shape shape = SHAPES.get(event.getClass());
            try {
                if (shape == null || isOfAny(event.getClass(), mods) || isOfAny(shape.factory().get(event).getClass(),
                        mods)) {
                    continue;
                }
                List<ModTake> out = takeOut(event, listener -> {
                    String mod = findModOf(listener.getClass());
                    return mod != null && mods.contains(mod) ? mod : null;
                });
                for (ModTake one : out) {
                    GameRegistrations.getJournal().addTake(one.mod(), one.take());
                }
                count += out.size();
                touched += out.isEmpty() ? 0 : 1;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.info("[Hotwire] the listeners of {} on {} stay: {}", mods, event.getClass().getName(),
                        e.toString());
            }
        }
        if (count > 0) {
            LOGGER.info("[Hotwire] {} listeners of {} came out of {} events of mods' own making, of {} noted",
                    count, mods, touched, events.size());
        } else {
            LOGGER.debug("[Hotwire] no listener of {} was on the {} events of mods' own making noted", mods,
                    events.size());
        }
    }

    private static boolean isOfAny(Class<?> type, Collection<String> mods) {
        String mod = findModOf(type);
        return mod != null && mods.contains(mod);
    }

    private static @Nullable String findModOf(Class<?> type) {
        return Owners.findModOf(type.isHidden() ? type.getNestHost() : type);
    }

    record ModTake(String mod, RegistrationJournal.Take take) {
    }

    static List<ModTake> takeOut(Object event, Function<Object, @Nullable String> ownerOf)
            throws ReflectiveOperationException {
        Shape shape = findMember(SHAPES.get(event.getClass()), event.getClass());
        List<ModTake> out = new ArrayList<>();

        List<Object> written = new ArrayList<>();
        List<Object[]> before = new ArrayList<>();
        synchronized (shape.lock().get(event)) {
            for (Object phase : (List<?>) shape.sorted().get(event)) {
                if (phase == null) {
                    continue;
                }
                Field array = findMember(ARRAYS.get(phase.getClass()), phase.getClass());
                Object[] listeners = (Object[]) array.get(phase);
                Object[] staying = new Object[listeners.length];
                int count = 0;
                for (int at = 0; at < listeners.length; at++) {
                    String mod = ownerOf.apply(listeners[at]);
                    if (mod == null) {
                        staying[count++] = listeners[at];
                    } else {
                        out.add(new ModTake(mod, new ListenerTake(event, phase, listeners[at], at, mod)));
                    }
                }
                if (count < listeners.length) {
                    Object[] now = Arrays.copyOf(listeners, count);
                    System.arraycopy(staying, 0, now, 0, count);
                    array.set(phase, now);
                    written.add(phase);
                    before.add(listeners);
                }
            }
            if (!out.isEmpty()) {
                try {
                    rebuild(event, shape);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    for (int at = 0; at < written.size(); at++) {
                        Object phase = written.get(at);
                        findMember(ARRAYS.get(phase.getClass()), phase.getClass()).set(phase, before.get(at));
                    }
                    throw e;
                }
            }
        }
        return out;
    }

    private static void rebuild(Object event, Shape shape) throws ReflectiveOperationException {
        int total = 0;
        for (Object phase : (List<?>) shape.sorted().get(event)) {
            if (phase == null) {
                continue;
            }
            total += ((Object[]) findMember(ARRAYS.get(phase.getClass()), phase.getClass()).get(phase)).length;
        }
        int count = total;
        ReflectiveOperationException[] failed = new ReflectiveOperationException[1];
        Tripwire.runAsHotwire(() -> {
            try {
                shape.rebuild().invoke(event, count);
            } catch (IllegalAccessException e) {
                failed[0] = e;
            } catch (InvocationTargetException e) {
                throw new IllegalStateException("the event's rebuild threw", e.getCause());
            }
        });
        if (failed[0] != null) {
            throw failed[0];
        }
    }

    private static final class ListenerTake implements RegistrationJournal.Take {
        private final WeakReference<Object> event;
        private final WeakReference<Object> phase;
        private final Object listener;
        private final int at;
        private final String mod;

        ListenerTake(Object event, Object phase, Object listener, int at, String mod) {
            this.event = new WeakReference<>(event);
            this.phase = new WeakReference<>(phase);
            this.listener = listener;
            this.at = at;
            this.mod = mod;
        }

        @Override
        @SuppressWarnings("ReferenceEquality")
        public void restore() {
            Object event = this.event.get();
            Object phase = this.phase.get();
            Shape shape = event == null ? null : SHAPES.get(event.getClass());
            if (event == null || phase == null || shape == null) {
                return;
            }
            try {
                synchronized (shape.lock().get(event)) {
                    Field array = findMember(ARRAYS.get(phase.getClass()), phase.getClass());
                    Object[] listeners = (Object[]) array.get(phase);
                    for (Object existing : listeners) {
                        if (existing == this.listener) {
                            return;
                        }
                    }
                    int place = Math.min(this.at, listeners.length);
                    Object[] placed = Arrays.copyOf(listeners, listeners.length + 1);
                    System.arraycopy(listeners, place, placed, place + 1, listeners.length - place);
                    placed[place] = this.listener;
                    array.set(phase, placed);
                    rebuild(event, shape);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String describe() {
            Object event = this.event.get();
            return "a listener of " + this.mod + " on " + (event == null ? "an event gone" : event.getClass()
                    .getName());
        }

        @Override
        public boolean isStale() {
            return this.event.get() == null || this.phase.get() == null;
        }
    }

    private static @Nullable Shape findShape(Class<?> type) {
        Field lock = findOnly(type, Object.class);
        Field factory = findOnly(type, Function.class);
        Field sorted = findOnly(type, List.class);
        Method rebuild = null;
        try {
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isStatic(method.getModifiers()) && method.getReturnType() == void.class
                        && method.getParameterCount() == 1 && method.getParameterTypes()[0] == int.class) {
                    if (rebuild != null) {
                        return null;
                    }
                    rebuild = method;
                }
            }
            if (rebuild == null || lock == null || factory == null || sorted == null) {
                return null;
            }
            rebuild.setAccessible(true);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
        return new Shape(lock, factory, sorted, rebuild);
    }

    private static @Nullable Field findOnly(Class<?> type, Class<?> kind) {
        Field found = null;
        try {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType() == kind) {
                    if (found != null) {
                        return null;
                    }
                    found = field;
                }
            }
            if (found != null) {
                found.setAccessible(true);
            }
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
        return found;
    }

    private static <T> T findMember(@Nullable T member, Class<?> of) {
        if (member == null) {
            throw new IllegalStateException(of.getName() + " is not of the shape asked for");
        }
        return member;
    }
}
