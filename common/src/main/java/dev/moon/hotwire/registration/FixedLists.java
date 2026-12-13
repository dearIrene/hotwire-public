package dev.moon.hotwire.registration;

import com.google.common.collect.MapMaker;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Games;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FixedLists {
    private static final Logger LOGGER = LoggerFactory.getLogger(FixedLists.class);

    interface Walk {
        ElementOwners getOwners();

        List<String> getMods();

        boolean isInSmall();

        void setInSmall(boolean small);

        ElementLook getLook();

        List<Removal> getRemovalsOf(String mod);

        StaticRecomputer.Writer getWriter();

        FirstLists getFirstLists();

        @Nullable Set<String> joinUnder(@Nullable Set<String> so, Object item, String owner);
    }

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

    private record Plan(List<Object> retained, Map<String, List<Removal>> out, List<?> first,
            @Nullable Set<String> under) {
    }

    private static final class NotedList implements ElementTakes.TwoStepTake, Consumer<String> {
        private final Supplier<@Nullable Object> current;
        private final Supplier<@Nullable Plan> ask;
        private final Consumer<Plan> write;
        private @Nullable Object askedOf;
        private @Nullable Plan answer;

        NotedList(Supplier<@Nullable Object> current, Supplier<@Nullable Plan> ask, Consumer<Plan> write) {
            this.current = current;
            this.ask = ask;
            this.write = write;
        }

        @Override
        public void askAhead() {
            this.askedOf = this.current.get();
            this.answer = this.ask.get();
        }

        @Override
        @SuppressWarnings("ReferenceEquality")
        public void accept(String mod) {
            boolean answered = this.askedOf != null && this.askedOf == this.current.get();
            Plan plan = answered ? this.answer : this.ask.get();
            this.askedOf = null;
            this.answer = null;
            if (plan != null) {
                this.write.accept(plan);
            }
        }
    }

    private static void noteOrWrite(Walk walk, Plan plan, Supplier<@Nullable Object> current,
            Supplier<@Nullable Plan> ask, Consumer<Plan> write) {
        if (!ElementLook.isLooking()) {
            write.accept(plan);
            return;
        }

        walk.getLook().hasNoted(new ElementTakes.FunctionTake(() -> {
            Plan now = ask.get();
            return now == null ? null : now.out().keySet().iterator().next();
        }, new NotedList(current, ask, write), plan.under()));
    }

    static void removeFromValue(Walk walk, Map<Object, Object> entries, Object key) {
        Plan plan = planValue(walk, entries, key, ElementLook.isLooking());
        if (plan != null) {
            WeakReference<Map<Object, Object>> weak = new WeakReference<>(entries);
            noteOrWrite(walk, plan, () -> {
                Map<Object, Object> now = weak.get();
                return now == null ? null : now.get(key);
            }, () -> {
                Map<Object, Object> now = weak.get();
                return now == null ? null : planValue(walk, now, key, false);
            }, found -> {
                Map<Object, Object> now = weak.get();
                if (now != null) {
                    writeValue(walk, now, key, found);
                }
            });
        }
    }

    private static @Nullable Plan planValue(Walk walk, Map<Object, Object> entries, Object key, boolean look) {
        if (!(entries.get(key) instanceof List<?> now) || !isPlainList(now)) {
            return null;
        }
        boolean outer = walk.isInSmall();
        walk.setInSmall(now.size() <= CollectionReferences.WRAPPERS_IN);
        List<Object> retained = new ArrayList<>();
        Map<String, List<Removal>> out = new LinkedHashMap<>();
        @Nullable Set<String> under = Set.of();
        for (int index = 0; index < now.size(); index++) {
            Object item = now.get(index);
            String mod = item == null ? null : walk.getOwners().findOwnerOf(item, walk.isInSmall());
            if (mod != null) {
                under = look ? walk.joinUnder(under, item, mod) : under;
                out.computeIfAbsent(mod, any -> new ArrayList<>())
                        .add(new Removal.InFixedValue(entries, key, index, item, walk.getFirstLists().findFirst(now),
                                walk.getFirstLists()));
            } else {
                retained.add(item);
            }
        }
        walk.setInSmall(outer);
        return out.isEmpty() ? null : new Plan(retained, out, walk.getFirstLists().findFirst(now), under);
    }

    private static void writeValue(Walk walk, Map<Object, Object> entries, Object key, Plan plan) {
        Object game = plan.out().isEmpty() ? null : Games.getNow().getTables().findGameDefault(entries, key);
        Object was = entries.get(key);
        if (game != null && was != null) {
            entries.put(key, game);
            walk.getRemovalsOf(plan.out().keySet().iterator().next()).add(new Removal.InMapValue(entries, key, was,
                    game));
            return;
        }
        entries.put(key, walk.getFirstLists().findHolderList(plan.retained(), plan.first()));
        plan.out().forEach((mod, removed) -> walk.getRemovalsOf(mod).addAll(removed));
    }

    static void removeFromField(Walk walk, FieldSlots.Slot field, @Nullable Object holder) {
        Plan plan = planField(walk, field, holder, ElementLook.isLooking());
        if (plan == null) {
            return;
        }
        if (holder == null) {
            noteOrWrite(walk, plan, () -> CollectionParts.read(field, null), () -> planField(walk, field, null, false),
                    found -> writeField(walk, field, null, found));
            return;
        }
        WeakReference<Object> weak = new WeakReference<>(holder);
        noteOrWrite(walk, plan, () -> {
            Object now = weak.get();
            return now == null ? null : CollectionParts.read(field, now);
        }, () -> {
            Object now = weak.get();
            return now == null ? null : planField(walk, field, now, false);
        }, found -> {
            Object now = weak.get();
            if (now != null) {
                writeField(walk, field, now, found);
            }
        });
    }

    private static @Nullable Plan planField(Walk walk, FieldSlots.Slot field, @Nullable Object holder, boolean look) {
        if (!(CollectionParts.read(field, holder) instanceof List<?> now) || !isPlainList(now)) {
            return null;
        }

        boolean outer = walk.isInSmall();
        walk.setInSmall(now.size() <= CollectionReferences.WRAPPERS_IN);
        List<Object> retained = new ArrayList<>();
        Map<String, List<Removal>> out = new LinkedHashMap<>();
        @Nullable Set<String> under = Set.of();
        for (int index = 0; index < now.size(); index++) {
            Object item = now.get(index);
            String mod = item == null ? null : walk.getOwners().findOwnerOf(item, walk.isInSmall());
            if (mod != null) {
                under = look ? walk.joinUnder(under, item, mod) : under;
                out.computeIfAbsent(mod, any -> new ArrayList<>())
                        .add(new Removal.InFixedList(field, holder, index, item, walk.getWriter(),
                                walk.getFirstLists().findFirst(now), walk.getFirstLists()));
            } else {
                retained.add(item);
            }
        }
        walk.setInSmall(outer);

        if (retained.isEmpty() && (!look || out.size() == 1)
                && now.stream().allMatch(item -> item instanceof Enum<?>)) {
            return null;
        }
        return out.isEmpty() ? null : new Plan(retained, out, walk.getFirstLists().findFirst(now), under);
    }

    private static void writeField(Walk walk, FieldSlots.Slot field, @Nullable Object holder, Plan plan) {
        try {
            walk.getWriter().write(field, holder, walk.getFirstLists().findHolderList(plan.retained(), plan.first()));
            plan.out().forEach((mod, removed) -> walk.getRemovalsOf(mod).addAll(removed));
        } catch (IllegalAccessException e) {
            LOGGER.warn("[Hotwire] {} keeps {}'s elements: {}", field, plan.out().keySet(), e.toString());
        }
    }
}
