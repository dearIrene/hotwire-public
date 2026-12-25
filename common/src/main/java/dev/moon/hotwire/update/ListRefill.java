package dev.moon.hotwire.update;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.Fields;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ListRefill {
    private static final Logger LOGGER = LoggerFactory.getLogger(ListRefill.class);

    private static final int STEPS = 5;
    private static final int MOST = 20_000;
    private static final Set<Class<?>> CHANGEABLE = Set.of(HashMap.class, LinkedHashMap.class, TreeMap.class,
            Hashtable.class, ConcurrentHashMap.class);

    private final Method maker;
    private final Map<String, Object> live;
    private final Map<String, Object> before;

    private ListRefill(Method maker, Map<String, Object> live, Map<String, Object> before) {
        this.maker = maker;
        this.live = live;
        this.before = before;
    }

    static ListRefill find(String maker, Function<String, @Nullable Class<?>> loaded, Set<Class<?>> theirs)
            throws RebuildException {
        String owner = maker.substring(0, maker.indexOf('.'));
        try {
            Class<?> type = loaded.apply(owner);
            if (type == null) {
                throw RebuildException.ofRestartOnly(owner + " made a list at the start and is not loaded");
            }
            Method method = type.getDeclaredMethod(maker.substring(maker.indexOf('.') + 1, maker.indexOf('(')));
            method.setAccessible(true);
            Object made = make(method);
            Map<String, Object> before = findNamed(made);
            List<Map<String, Object>> same = new ArrayList<>();
            for (Object one : findLike(made, theirs)) {
                Map<String, Object> named = findNamed(one);
                if (named.keySet().equals(before.keySet())) {
                    same.add(named);
                }
            }
            if (before.isEmpty() || same.size() != 1 || !CHANGEABLE.contains(same.getFirst().getClass())) {
                throw RebuildException.ofRestartOnly("which list " + maker + " made at the start cannot be told: "
                        + same.size() + " are like it");
            }
            return new ListRefill(method, same.getFirst(), Map.copyOf(before));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw RebuildException.ofRestartOnly("the list " + maker + " makes could not be read", e);
        }
    }

    private static Object make(Method maker) throws ReflectiveOperationException {
        boolean before = Tripwire.markHotwireWork(true);
        try {
            return Objects.requireNonNull(maker.invoke(null));
        } finally {
            Tripwire.markHotwireWork(before);
        }
    }

    void apply() {
        try {
            Map<String, Object> now = findNamed(make(this.maker));
            LOGGER.info("[Hotwire] the list {}.{} makes: {}", this.maker.getDeclaringClass().getName(),
                    this.maker.getName(), fill(this.live, this.before, now));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("the new version's " + this.maker + " threw", e);
        }
    }

    static String fill(Map<String, Object> live, Map<String, Object> before, Map<String, Object> now) {
        List<String> added = new ArrayList<>();
        now.forEach((name, one) -> {
            Object was = before.get(name);
            if (was == null || was.getClass() != one.getClass()) {
                live.put(name, one);
                added.add(name);
            }
        });
        List<String> gone = before.keySet().stream().filter(name -> !now.containsKey(name)).sorted().toList();
        gone.forEach(live::remove);
        return added + " new, " + gone + " gone";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findNamed(Object holder) throws IllegalAccessException {
        Map<String, Object> found = Map.of();
        for (FieldSlots.Slot field : Fields.getReferenceFields(holder.getClass(), false)) {
            if (field.get(holder) instanceof Map<?, ?> map && !map.isEmpty()
                    && map.entrySet().stream().allMatch(entry -> entry.getKey() instanceof String
                            && entry.getValue() != null)) {
                if (!found.isEmpty()) {
                    return Map.of();
                }
                found = (Map<String, Object>) map;
            }
        }
        return found;
    }

    private static Set<Object> findLike(Object made, Set<Class<?>> theirs) throws IllegalAccessException {
        Set<Object> like = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> level = new ArrayDeque<>();
        for (Class<?> type : theirs) {
            if (FieldSlots.isSetUp(type)) {
                for (FieldSlots.Slot field : Fields.getReferenceFields(type, true)) {
                    Object held = field.get(null);
                    if (held != null) {
                        level.add(held);
                    }
                }
            }
        }
        for (int step = 0; step < STEPS; step++) {
            Deque<Object> next = new ArrayDeque<>();
            for (Object one : level) {
                if (seen.size() >= MOST || !seen.add(one)) {
                    continue;
                }
                if (one instanceof Map<?, ?> map && isOfTheJdk(one)) {
                    map.values().stream().filter(Objects::nonNull).forEach(next::add);
                } else if (one instanceof Collection<?> items && isOfTheJdk(one)) {
                    items.stream().filter(Objects::nonNull).forEach(next::add);
                } else if (theirs.contains(one.getClass())) {
                    if (one.getClass() == made.getClass() && getTexts(one).equals(getTexts(made))) {
                        like.add(one);
                    }
                    for (FieldSlots.Slot field : Fields.getReferenceFields(one.getClass(), false)) {
                        Object held = field.get(one);
                        if (held != null) {
                            next.add(held);
                        }
                    }
                }
            }
            level = next;
        }
        return like;
    }

    private static boolean isOfTheJdk(Object one) {
        return one.getClass().getName().startsWith("java.util.");
    }

    private static List<String> getTexts(Object one) throws IllegalAccessException {
        List<String> texts = new ArrayList<>();
        for (FieldSlots.Slot field : Fields.getReferenceFields(one.getClass(), false)) {
            if (field.get(one) instanceof String text) {
                texts.add(field.getName() + "=" + text);
            }
        }
        return texts;
    }
}
