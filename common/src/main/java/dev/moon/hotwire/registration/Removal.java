package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Games;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

public sealed interface Removal {
    void restore();

    String describe();

    @Nullable Object container();

    default void resetHolder(LazyFields lazy) {
    }

    default void restoreHolder(LazyFields lazy) {
    }

    record InList(List<Object> list, int index, Object element, boolean inPlace) implements Removal {
        @Override
        public Object container() {
            return this.list;
        }

        @Override
        public void restore() {
            if (this.inPlace) {
                if (this.index < this.list.size() && this.list.get(this.index) == null) {
                    this.list.set(this.index, this.element);
                }
            } else if (!containsSame(this.list, this.element)) {
                try {
                    this.list.add(Math.min(this.index, this.list.size()), this.element);
                } catch (UnsupportedOperationException byPlace) {
                    this.list.add(this.element);
                }
            }
        }

        @Override
        public String describe() {
            return "a list of " + this.list.size() + " (" + describeKind(this.element) + ")";
        }

        @Override
        public void resetHolder(LazyFields lazy) {
            lazy.resetFor(this.list);
        }

        @Override
        public void restoreHolder(LazyFields lazy) {
            lazy.restoreFor(this.list);
        }
    }

    record InCollection(Collection<Object> collection, Object element) implements Removal {
        @Override
        public Object container() {
            return this.collection;
        }

        @Override
        public void restore() {
            ElementTakes.changeOnItsThread(this.collection, () -> {
                if (!containsSame(this.collection, this.element)) {
                    this.collection.add(this.element);
                }
            });
        }

        @Override
        public String describe() {
            return "a set of " + this.collection.size() + " (" + describeKind(this.element) + ")";
        }

        @Override
        public void resetHolder(LazyFields lazy) {
            lazy.resetFor(this.collection);
        }

        @Override
        public void restoreHolder(LazyFields lazy) {
            lazy.restoreFor(this.collection);
        }
    }

    final class InArray implements Removal {
        private final Object[] array;
        private final int index;
        private final Object element;
        private final Object standIn;

        InArray(Object[] array, int index, Object element, Object standIn) {
            this.array = array;
            this.index = index;
            this.element = element;
            this.standIn = standIn;
        }

        @Override
        public Object container() {
            return this.array;
        }

        @Override
        @SuppressWarnings("ReferenceEquality")
        public void restore() {
            if (this.index < this.array.length && this.array[this.index] == this.standIn) {
                this.array[this.index] = this.element;
            }
        }

        @Override
        public String describe() {
            return "an array of " + this.array.length + " (" + describeKind(this.element) + ")";
        }
    }

    record InFixedList(FieldSlots.Slot field, @Nullable Object holder, int index, Object element,
            StaticRecomputer.Writer writer, List<?> first, FixedLists.FirstLists firsts) implements Removal {
        @Override
        public @Nullable Object container() {
            return CollectionParts.read(this.field, this.holder);
        }

        @Override
        public void restore() {
            if (!(CollectionParts.read(this.field, this.holder) instanceof List<?> now)
                    || containsSame(now, this.element)) {
                return;
            }
            List<Object> back = new ArrayList<>(now);
            back.add(Math.min(this.index, back.size()), this.element);
            try {
                this.writer.write(this.field, this.holder, this.firsts.findHolderList(back, this.first));
            } catch (IllegalAccessException e) {
                LoggerFactory.getLogger(Removal.class).warn("[Hotwire] {} could not be given its element back",
                        this.field, e);
            }
        }

        @Override
        public String describe() {
            return "a fixed list of " + this.field.getDeclaringClass().getSimpleName() + "." + this.field.getName()
                    + " (" + describeKind(this.element) + ")";
        }
    }

    record InFixedMultimap(FieldSlots.Slot field, @Nullable Object holder,
            com.google.common.collect.ImmutableMultimap<Object, Object> first, List<Object> values,
            StaticRecomputer.Writer writer) implements Removal {
        @Override
        public @Nullable Object container() {
            return CollectionParts.read(this.field, this.holder);
        }

        @Override
        public void restore() {
            try {
                this.writer.write(this.field, this.holder, FixedMultimaps.putBack(this.first, this.values));
            } catch (IllegalAccessException e) {
                LoggerFactory.getLogger(Removal.class).warn("[Hotwire] {} could not be given its values back",
                        this.field, e);
            }
        }

        @Override
        public String describe() {
            return "a fixed multimap of " + this.field.getDeclaringClass().getSimpleName() + "."
                    + this.field.getName();
        }
    }

    record InFixedValue(Map<Object, Object> map, Object key, int index, Object element, List<?> first,
            FixedLists.FirstLists firsts) implements Removal {
        @Override
        public Object container() {
            return this.map;
        }

        @Override
        public void restore() {
            if (!(this.map.get(this.key) instanceof List<?> now) || containsSame(now, this.element)) {
                return;
            }
            List<Object> back = new ArrayList<>(now);
            back.add(Math.min(this.index, back.size()), this.element);
            this.map.put(this.key, this.firsts.findHolderList(back, this.first));
        }

        @Override
        public String describe() {
            return "a fixed list in a map of " + this.map.size() + " (" + describeKind(this.key) + " to "
                    + describeKind(this.element) + ")";
        }
    }

    record InField(Object holder, FieldSlots.Slot field, Object mods, Object inner, StaticRecomputer.Writer writer)
            implements Removal {
        @Override
        public Object container() {
            return this.holder;
        }

        @Override
        @SuppressWarnings("ReferenceEquality")
        public void restore() {
            try {
                if (this.field.get(this.holder) == this.inner) {
                    this.writer.write(this.field, this.holder, this.mods);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LoggerFactory.getLogger(Removal.class).info("[Hotwire] {}.{} keeps what it was given: {}",
                        this.holder.getClass().getName(), this.field.getName(), e.toString());
            }
        }

        @Override
        public String describe() {
            return "a field of " + this.holder.getClass().getSimpleName() + " (" + describeKind(this.mods) + ")";
        }
    }

    record InListPlace(List<Object> list, int index, Object mods, Object inner) implements Removal {
        @Override
        public Object container() {
            return this.list;
        }

        @Override
        @SuppressWarnings("ReferenceEquality")
        public void restore() {
            if (this.index < this.list.size() && this.list.get(this.index) == this.inner) {
                this.list.set(this.index, this.mods);
            }
        }

        @Override
        public String describe() {
            return "a list's place (" + this.mods.getClass().getSimpleName() + ")";
        }
    }

    record InMapValue(Map<Object, Object> map, Object key, Object mods, Object inner) implements Removal {
        @Override
        public Object container() {
            return this.map;
        }

        @Override
        public void restore() {
            ElementTakes.changeOnItsThread(this.map, () -> {
                if (this.map.replace(this.key, this.inner, this.mods)) {
                    Games.getNow().getTables().releaseGameDefault(this.inner);
                }
            });
        }

        @Override
        public String describe() {
            return "a map's value (" + this.mods.getClass().getSimpleName() + ")";
        }
    }

    record InMap(Map<Object, Object> map, Object key, Object value) implements Removal {
        @Override
        public Object container() {
            return this.map;
        }

        @Override
        public void restore() {
            ElementTakes.changeOnItsThread(this.map, () -> this.map.putIfAbsent(this.key, this.value));
        }

        @Override
        public String describe() {
            return "a map of " + this.map.size() + " (" + describeKind(this.key) + " to " + describeKind(this.value)
                    + ")";
        }
    }

    private static String describeKind(@Nullable Object value) {
        return value == null ? "null" : ValueOwners.isPlain(value) ? String.valueOf(value)
                : value.getClass().getSimpleName();
    }

    static void restoreFixedLists(List<InFixedList> all) {
        IdentityHashMap<Object, List<InFixedList>> byList = new IdentityHashMap<>();
        for (InFixedList one : all) {
            if (one.container() instanceof List<?> now) {
                byList.computeIfAbsent(now, any -> new ArrayList<>()).add(one);
            }
        }
        byList.forEach((list, group) -> {
            InFixedList first = group.getFirst();
            List<?> now = (List<?>) list;
            Set<Object> wanted = Collections.newSetFromMap(new IdentityHashMap<>());
            wanted.addAll(now);
            group.forEach(one -> wanted.add(one.element()));
            List<Object> back = new ArrayList<>(wanted.size());
            Set<Object> placed = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object item : first.first()) {
                if (wanted.contains(item) && placed.add(item)) {
                    back.add(item);
                }
            }
            for (Object item : now) {
                if (placed.add(item)) {
                    back.add(item);
                }
            }
            try {
                first.writer().write(first.field(), first.holder(), first.firsts().findHolderList(back, first.first()));
            } catch (IllegalAccessException e) {
                LoggerFactory.getLogger(Removal.class).warn("[Hotwire] {} could not be given its elements back",
                        first.field(), e);
            }
        });
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean containsSame(Collection<?> items, Object element) {
        for (Object item : items) {
            if (item == element) {
                return true;
            }
        }
        return false;
    }
}
