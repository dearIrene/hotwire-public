package dev.moon.hotwire.registration;

import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.MapMaker;
import dev.moon.hotwire.redefine.FieldSlots;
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

    private record Plan(ImmutableMultimap<Object, Object> first, Map<String, List<Object>> values) {
    }

    static boolean isFixed(@Nullable Object value) {
        return value != null && isFixedType(value.getClass());
    }

    static boolean isFixedType(Class<?> type) {
        return ImmutableListMultimap.class.isAssignableFrom(type) || ImmutableSetMultimap.class.isAssignableFrom(type);
    }

    static void removeFromField(ModSearch search, FieldSlots.Slot field, @Nullable Object holder) {
        Plan plan = plan(search, field, holder);
        if (plan != null) {
            write(search, field, holder, plan);
        }
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Plan plan(ModSearch search, FieldSlots.Slot field, @Nullable Object holder) {
        if (!(CollectionParts.read(field, holder) instanceof ImmutableMultimap<?, ?> found) || !isFixed(found)) {
            return null;
        }
        Map<String, List<Object>> values = new LinkedHashMap<>();
        for (Object value : ((ImmutableMultimap<Object, Object>) found).values()) {
            String mod = value == null ? null : search.getOwners().findOwnerOf(value, false);
            if (mod != null) {
                values.computeIfAbsent(mod, any -> new ArrayList<>()).add(value);
            }
        }
        return values.isEmpty() ? null : new Plan(findFirst((ImmutableMultimap<Object, Object>) found), values);
    }

    private static void write(ModSearch search, FieldSlots.Slot field, @Nullable Object holder, Plan plan) {
        Set<Object> out = findOut(plan.first());
        plan.values().values().forEach(out::addAll);
        try {
            search.getWriter().write(field, holder, makeFrom(plan.first()));
            plan.values().forEach((mod, values) -> search.getRemovalsOf(mod).add(new Removal.InFixedMultimap(field,
                    holder, plan.first(), values, search.getWriter())));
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
