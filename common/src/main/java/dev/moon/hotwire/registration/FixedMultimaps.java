package dev.moon.hotwire.registration;

import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.MapMaker;
import dev.moon.hotwire.redefine.FieldSlots;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@SuppressWarnings("CollectionUndefinedEquality")
final class FixedMultimaps {
    private static final Logger LOGGER = LoggerFactory.getLogger(FixedMultimaps.class);

    private static final Map<Object, ImmutableMultimap<Object, Object>> FIRSTS = new MapMaker().weakKeys().makeMap();
    private static final Map<Object, Set<Object>> OUT = new MapMaker().weakKeys().makeMap();

    private FixedMultimaps() {
    }

    private record Plan(ImmutableMultimap<Object, Object> first, Map<String, List<Object>> values,
            @Nullable Set<String> under) {
    }

    static boolean isFixed(@Nullable Object value) {
        return value instanceof ImmutableListMultimap<?, ?> || value instanceof ImmutableSetMultimap<?, ?>;
    }

    static void removeFromField(FixedLists.Walk walk, FieldSlots.Slot field, @Nullable Object holder) {
        Plan plan = plan(walk, field, holder, ElementLook.isLooking());
        if (plan == null) {
            return;
        }
        if (!ElementLook.isLooking()) {
            write(walk, field, holder, plan);
            return;
        }
        WeakReference<@Nullable Object> weak = new WeakReference<>(holder);
        boolean isStatic = holder == null;
        walk.getLook().hasNoted(new ElementTakes.FunctionTake(() -> {
            Object now = weak.get();
            Plan asked = isStatic || now != null ? plan(walk, field, now, false) : null;
            return asked == null ? null : asked.values().keySet().iterator().next();
        }, mod -> {
            Object now = weak.get();
            Plan asked = isStatic || now != null ? plan(walk, field, now, false) : null;
            if (asked != null) {
                write(walk, field, now, asked);
            }
        }, plan.under()));
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Plan plan(FixedLists.Walk walk, FieldSlots.Slot field, @Nullable Object holder,
            boolean look) {
        if (!(CollectionParts.read(field, holder) instanceof ImmutableMultimap<?, ?> found) || !isFixed(found)) {
            return null;
        }
        Map<String, List<Object>> values = new LinkedHashMap<>();
        @Nullable Set<String> under = Set.of();
        for (Object value : ((ImmutableMultimap<Object, Object>) found).values()) {
            String mod = value == null ? null : walk.getOwners().findOwnerOf(value, false);
            if (mod != null) {
                under = look ? walk.joinUnder(under, value, mod) : under;
                values.computeIfAbsent(mod, any -> new ArrayList<>()).add(value);
            }
        }
        return values.isEmpty() ? null
                : new Plan(findFirst((ImmutableMultimap<Object, Object>) found), values, under);
    }

    private static void write(FixedLists.Walk walk, FieldSlots.Slot field, @Nullable Object holder, Plan plan) {
        Set<Object> out = findOut(plan.first());
        plan.values().values().forEach(out::addAll);
        try {
            walk.getWriter().write(field, holder, makeFrom(plan.first()));
            plan.values().forEach((mod, values) -> walk.getRemovalsOf(mod).add(new Removal.InFixedMultimap(field,
                    holder, plan.first(), values, walk.getWriter())));
        } catch (IllegalAccessException e) {
            plan.values().values().forEach(values -> values.forEach(out::remove));
            LOGGER.warn("[Hotwire] {} keeps {}'s values: {}", field, plan.values().keySet(), e.toString());
        }
    }

    static ImmutableMultimap<Object, Object> putBack(ImmutableMultimap<Object, Object> first, List<Object> values) {
        Set<Object> out = findOut(first);
        values.forEach(out::remove);
        return makeFrom(first);
    }

    static ImmutableMultimap<Object, Object> takeOutForTest(ImmutableMultimap<Object, Object> first, Object value) {
        findOut(first).add(value);
        return makeFrom(first);
    }

    static ImmutableMultimap<Object, Object> findFirst(ImmutableMultimap<Object, Object> now) {
        ImmutableMultimap<Object, Object> first = FIRSTS.get(now);
        return first == null ? now : first;
    }

    private static Set<Object> findOut(ImmutableMultimap<Object, Object> first) {
        return OUT.computeIfAbsent(first, any -> Collections.synchronizedSet(
                Collections.newSetFromMap(new IdentityHashMap<>())));
    }

    static ImmutableMultimap<Object, Object> makeFrom(ImmutableMultimap<Object, Object> first) {
        Set<Object> out = findOut(first);
        if (out.isEmpty()) {
            return first;
        }
        ImmutableMultimap.Builder<Object, Object> built = first instanceof ImmutableSetMultimap<?, ?>
                ? ImmutableSetMultimap.builder() : ImmutableListMultimap.builder();
        first.entries().forEach(entry -> {
            if (!out.contains(entry.getValue())) {
                built.put(entry.getKey(), entry.getValue());
            }
        });
        ImmutableMultimap<Object, Object> made = built.build();
        FIRSTS.put(made, first);
        return made;
    }
}
