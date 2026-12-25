package dev.moon.hotwire.registration;

import com.google.common.collect.MapMaker;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Games;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FixedLists {
    private static final Logger LOGGER = LoggerFactory.getLogger(FixedLists.class);

    private FixedLists() {
    }

    static final class FirstLists {
        private final Map<List<?>, List<?>> firsts = new MapMaker().weakKeys().makeMap();

        List<?> findFirst(List<?> list) {
            List<?> found = this.firsts.get(list);
            return found == null ? list : found;
        }

        @SuppressWarnings({"unchecked", "ReferenceEquality"})
        List<Object> findHolderList(List<Object> elements, List<?> first) {
            boolean same = elements.size() == first.size();
            for (int index = 0; same && index < elements.size(); index++) {
                same = elements.get(index) == first.get(index);
            }
            if (same) {
                return (List<Object>) first;
            }
            List<Object> copy = Collections.unmodifiableList(elements);
            this.firsts.put(copy, first);
            return copy;
        }
    }

    private static boolean isPlainList(List<?> list) {
        String name = list.getClass().getName();
        return name.startsWith("java.util.") || name.startsWith("com.google.common.collect.")
                || name.startsWith("kotlin.collections.");
    }

    private record Plan(List<Object> retained, Map<String, List<Removal>> out, List<?> first) {
    }

    static void removeFromValue(ModSearch search, Map<Object, Object> entries, Object key) {
        Plan plan = planValue(search, entries, key);
        if (plan != null) {
            writeValue(search, entries, key, plan);
        }
    }

    private static @Nullable Plan planValue(ModSearch search, Map<Object, Object> entries, Object key) {
        if (!(entries.get(key) instanceof List<?> now) || !isPlainList(now)) {
            return null;
        }
        boolean outer = search.isInSmall();
        search.setInSmall(now.size() <= CollectionReferences.WRAPPERS_IN);
        List<Object> retained = new ArrayList<>();
        Map<String, List<Removal>> out = new LinkedHashMap<>();
        for (int index = 0; index < now.size(); index++) {
            Object item = now.get(index);
            String mod = item == null ? null : search.getOwners().findOwnerOf(item, search.isInSmall());
            if (mod != null) {
                out.computeIfAbsent(mod, any -> new ArrayList<>())
                        .add(new Removal.InFixedValue(entries, key, index, item, search.getFirstLists().findFirst(now),
                                search.getFirstLists()));
            } else {
                retained.add(item);
            }
        }
        search.setInSmall(outer);
        return out.isEmpty() ? null : new Plan(retained, out, search.getFirstLists().findFirst(now));
    }

    private static void writeValue(ModSearch search, Map<Object, Object> entries, Object key, Plan plan) {
        Object game = plan.out().isEmpty() ? null : Games.getNow().getTables().findGameDefault(entries, key);
        Object was = entries.get(key);
        if (game != null && was != null) {
            entries.put(key, game);
            search.getRemovalsOf(plan.out().keySet().iterator().next()).add(new Removal.InMapValue(entries, key, was,
                    game));
            return;
        }
        entries.put(key, search.getFirstLists().findHolderList(plan.retained(), plan.first()));
        plan.out().forEach((mod, removed) -> search.getRemovalsOf(mod).addAll(removed));
    }

    static void removeFromField(ModSearch search, FieldSlots.Slot field, @Nullable Object holder) {
        Plan plan = planField(search, field, holder);
        if (plan != null) {
            writeField(search, field, holder, plan);
        }
    }

    private static @Nullable Plan planField(ModSearch search, FieldSlots.Slot field, @Nullable Object holder) {
        if (!(CollectionParts.read(field, holder) instanceof List<?> now) || !isPlainList(now)) {
            return null;
        }

        boolean outer = search.isInSmall();
        search.setInSmall(now.size() <= CollectionReferences.WRAPPERS_IN);
        List<Object> retained = new ArrayList<>();
        Map<String, List<Removal>> out = new LinkedHashMap<>();
        for (int index = 0; index < now.size(); index++) {
            Object item = now.get(index);
            String mod = item == null ? null : search.getOwners().findOwnerOf(item, search.isInSmall());
            if (mod != null) {
                out.computeIfAbsent(mod, any -> new ArrayList<>())
                        .add(new Removal.InFixedList(field, holder, index, item, search.getWriter(),
                                search.getFirstLists().findFirst(now), search.getFirstLists()));
            } else {
                retained.add(item);
            }
        }
        search.setInSmall(outer);

        if (retained.isEmpty() && now.stream().allMatch(item -> item instanceof Enum<?>)) {
            return null;
        }
        return out.isEmpty() ? null : new Plan(retained, out, search.getFirstLists().findFirst(now));
    }

    private static void writeField(ModSearch search, FieldSlots.Slot field, @Nullable Object holder, Plan plan) {
        try {
            search.getWriter().write(field, holder, search.getFirstLists().findHolderList(plan.retained(), plan.first()));
            plan.out().forEach((mod, removed) -> search.getRemovalsOf(mod).addAll(removed));
        } catch (IllegalAccessException e) {
            LOGGER.warn("[Hotwire] {} keeps {}'s elements: {}", field, plan.out().keySet(), e.toString());
        }
    }
}
