package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.seam.Games;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ElementTakes {
    private static final Logger LOGGER = LoggerFactory.getLogger(ElementTakes.class);
    private static final long SLOW_MILLIS = 1000;

    private ElementTakes() {
    }

    abstract static class NotedTake extends WeakReference<Object> implements Runnable {
        private final @Nullable Set<String> candidates;
        private final @Nullable Set<String> calledThrough;
        private final @Nullable String keptBy;
        private final boolean collected;

        NotedTake(@Nullable Object element, @Nullable Set<String> candidates, @Nullable Set<String> calledThrough,
                boolean collected, @Nullable String keptBy) {
            super(element);
            this.candidates = candidates;
            this.calledThrough = calledThrough;
            this.collected = collected;
            this.keptBy = keptBy;
        }

        abstract @Nullable String ask();

        abstract void take(String owner);

        boolean isRecordOfStaying(Predicate<String> off) {
            return false;
        }

        void askAhead() {
        }

        @Nullable Set<String> getCandidates() {
            return this.candidates;
        }

        @Nullable Set<String> getCalledThrough() {
            return this.calledThrough;
        }

        boolean isCollected() {
            return this.collected;
        }

        @Nullable String getKeptBy() {
            return this.keptBy;
        }

        @Override
        public void run() {
            String now = this.ask();
            if (now != null) {
                this.take(now);
            }
        }
    }

    static final class FunctionTake extends NotedTake {
        private final Supplier<@Nullable String> whose;
        private final Consumer<String> take;

        FunctionTake(Supplier<@Nullable String> whose, Consumer<String> take, @Nullable Set<String> candidates) {
            this(whose, take, candidates, null, false, null);
        }

        FunctionTake(Supplier<@Nullable String> whose, Consumer<String> take, @Nullable Set<String> candidates,
                @Nullable Set<String> calledThrough, boolean collected, @Nullable String keptBy) {
            super(null, candidates, calledThrough, collected, keptBy);
            this.whose = whose;
            this.take = take;
        }

        @Override
        @Nullable String ask() {
            return this.whose.get();
        }

        @Override
        void take(String owner) {
            this.take.accept(owner);
        }

        @Override
        void askAhead() {
            if (this.take instanceof TwoStepTake ahead) {
                ahead.askAhead();
            }
        }
    }

    static final class ItemTake extends NotedTake {
        private final WeakReference<Object> container;
        private final FixedLists.Walk walk;
        private final boolean small;
        private final boolean inList;

        ItemTake(Object element, WeakReference<Object> container, FixedLists.Walk walk, boolean small, boolean inList,
                @Nullable Set<String> candidates, @Nullable Set<String> calledThrough, @Nullable String keptBy) {
            super(element, candidates, calledThrough, true, keptBy);
            this.container = container;
            this.walk = walk;
            this.small = small;
            this.inList = inList;
        }

        @Override
        @Nullable String ask() {
            Object one = this.get();
            return one == null ? null : askOwner(this.walk, this.small, one, null, false);
        }

        @Override
        boolean isRecordOfStaying(Predicate<String> off) {
            return ElementOwners.isRecordOfStaying(null, this.get(), off);
        }

        @Override
        @SuppressWarnings("unchecked")
        void take(String owner) {
            Object now = this.container.get();
            Object one = this.get();
            if (now == null || one == null) {
                return;
            }
            if (this.inList) {
                takeOrUnwrapInList((List<Object>) now, one, owner, this.walk.getRemovalsOf(owner));
            } else {
                takeFromCollection((Collection<Object>) now, one, this.walk.getRemovalsOf(owner));
            }
        }
    }

    static final class MapTake extends NotedTake {
        private static final Object NONE = new Object();
        private static final Object WEAK = new Object();

        private final Object key;

        private final Object value;
        private final WeakReference<Object> container;
        private final FixedLists.Walk walk;
        private final boolean small;

        MapTake(@Nullable Object key, @Nullable Object value, WeakReference<Object> container, FixedLists.Walk walk,
                boolean small, @Nullable Set<String> candidates, @Nullable Set<String> calledThrough,
                @Nullable String keptBy) {
            super(value == null || isValue(value) ? null : value, candidates, calledThrough, true, keptBy);
            this.key = key == null ? NONE : isValue(key) ? key : new WeakReference<>(key);
            this.value = value == null ? NONE : isValue(value) ? value : WEAK;
            this.container = container;
            this.walk = walk;
            this.small = small;
        }

        @SuppressWarnings("ReferenceEquality")
        private boolean isGone() {
            return (this.key instanceof WeakReference<?> weak && weak.refersTo(null))
                    || (this.value == WEAK && this.refersTo(null));
        }

        @SuppressWarnings("ReferenceEquality")
        private @Nullable Object readKey() {
            return this.key == NONE ? null : this.key instanceof WeakReference<?> weak ? weak.get() : this.key;
        }

        @SuppressWarnings("ReferenceEquality")
        private @Nullable Object readValue() {
            return this.value == NONE ? null : this.value == WEAK ? this.get() : this.value;
        }

        @Override
        @Nullable String ask() {
            Object oneKey = this.readKey();
            Object oneValue = this.readValue();
            return this.isGone() ? null : askOwner(this.walk, this.small, oneValue, oneKey, true);
        }

        @Override
        boolean isRecordOfStaying(Predicate<String> off) {
            return ElementOwners.isRecordOfStaying(this.readKey(), this.readValue(), off);
        }

        @Override
        @SuppressWarnings("unchecked")
        void take(String owner) {
            Object now = this.container.get();
            Object oneKey = this.readKey();
            Object oneValue = this.readValue();
            if (now != null && !this.isGone()) {
                takeFromMap((Map<Object, Object>) now, oneKey, oneValue, this.walk.getRemovalsOf(owner));
            }
        }
    }

    private static @Nullable String askOwner(FixedLists.Walk walk, boolean small, @Nullable Object element,
            @Nullable Object key, boolean entry) {
        long began = System.nanoTime();
        boolean was = walk.isInSmall();
        walk.setInSmall(small);
        try {
            return entry ? walk.getOwners().findOwnerOfEntry(key, element, small)
                    : element == null ? null : walk.getOwners().findOwnerOf(element, small);
        } finally {
            walk.setInSmall(was);
            long millis = (System.nanoTime() - began) / 1_000_000;
            if (millis >= SLOW_ASK_MILLIS) {
                LOGGER.info("[Hotwire] asking whose a {} is took {} ms", element == null ? "null"
                        : element.getClass().getName(), millis);
            }
        }
    }

    static <C> Consumer<String> makeWeak(C container, BiConsumer<C, String> take) {
        WeakReference<C> weak = new WeakReference<>(container);
        return owner -> {
            C now = weak.get();
            if (now != null) {
                take.accept(now, owner);
            }
        };
    }

    interface ElementTake<C> {
        void take(C container, Object element, String owner);
    }

    static <C> Consumer<String> makeWeak(C container, Object element, ElementTake<C> take) {
        WeakReference<Object> elementRef = new WeakReference<>(element);
        return makeWeak(container, (now, owner) -> {
            Object one = elementRef.get();
            if (one != null) {
                take.take(now, one, owner);
            }
        });
    }

    static Supplier<@Nullable String> askWeak(Object element, Function<Object, @Nullable String> asked) {
        WeakReference<Object> elementRef = new WeakReference<>(element);
        return () -> {
            Object one = elementRef.get();
            return one == null ? null : asked.apply(one);
        };
    }

    interface EntryTake<C> {
        void take(C container, Object key, Object value, String owner);
    }

    interface EntryAsk {
        @Nullable String ask(@Nullable Object key, @Nullable Object value);
    }

    private static @Nullable WeakReference<Object> hold(@Nullable Object one) {
        if (one == null) {
            return null;
        }
        return isValue(one) ? new StrongReference(one) : new WeakReference<>(one);
    }

    private static boolean isValue(Object one) {
        return one instanceof String || one instanceof Integer || one instanceof Long || one instanceof Short
                || one instanceof Byte || one instanceof Character || one instanceof Boolean || one instanceof Float
                || one instanceof Double;
    }

    private static final class StrongReference extends WeakReference<Object> {
        @SuppressWarnings({"unused", "FieldCanBeLocal"})
        private final Object value;

        private StrongReference(Object value) {
            super(value);
            this.value = value;
        }
    }

    private static boolean isGone(@Nullable WeakReference<Object> elementRef) {
        return elementRef != null && elementRef.refersTo(null);
    }

    private static @Nullable Object read(@Nullable WeakReference<Object> elementRef) {
        return elementRef == null ? null : elementRef.get();
    }

    @SuppressWarnings("NullAway")
    static <C> Consumer<String> makeWeakEntry(C container, @Nullable Object key, @Nullable Object value,
            EntryTake<C> take) {
        WeakReference<Object> keyRef = hold(key);
        WeakReference<Object> valueRef = hold(value);
        return makeWeak(container, (now, owner) -> {
            Object oneKey = read(keyRef);
            Object oneValue = read(valueRef);
            if (!isGone(keyRef) && !isGone(valueRef)) {
                take.take(now, oneKey, oneValue, owner);
            }
        });
    }

    static Supplier<@Nullable String> askWeakEntry(@Nullable Object key, @Nullable Object value, EntryAsk asked) {
        WeakReference<Object> keyRef = hold(key);
        WeakReference<Object> valueRef = hold(value);
        return () -> {
            Object oneKey = read(keyRef);
            Object oneValue = read(valueRef);
            return isGone(keyRef) || isGone(valueRef) ? null : asked.ask(oneKey, oneValue);
        };
    }

    interface TwoStepTake {
        void askAhead();
    }

    record Answers(List<Runnable> takes, List<Object> containers, List<@Nullable String> owners,
            IdentityHashMap<Object, Long> prints, Set<Object> movedSinceLook) {
    }

    private static final Object NOWHERE = new Object();
    private static final long SLOW_ASK_MILLIS = 30;

    static Supplier<@Nullable String> timeAsk(Supplier<@Nullable String> asked, String of) {
        return () -> {
            long began = System.nanoTime();
            try {
                return asked.get();
            } finally {
                long millis = (System.nanoTime() - began) / 1_000_000;
                if (millis >= SLOW_ASK_MILLIS) {
                    LOGGER.info("[Hotwire] asking whose a {} is took {} ms", of, millis);
                }
            }
        };
    }

    @SuppressWarnings("ReferenceEquality")

    static Answers prepare(List<Runnable> noted, Collection<String> mods, List<Object> containers,
            ToLongFunction<Object> lookPrints, Predicate<Object> ofRemoval) {
        List<Runnable> takes = new ArrayList<>();
        List<Object> where = new ArrayList<>();
        List<@Nullable String> owners = new ArrayList<>();
        IdentityHashMap<Object, Long> prints = new IdentityHashMap<>();
        for (int at = 0; at < noted.size(); at++) {
            Runnable take = noted.get(at);
            Object container = at < containers.size() ? containers.get(at) : NOWHERE;
            String owner = null;
            if (take instanceof NotedTake filed) {
                if (filed.getKeptBy() != null && mods.contains(filed.getKeptBy())) {
                    continue;
                }
                if (filed.getCandidates() != null && Collections.disjoint(filed.getCandidates(), mods)) {
                    String answer = isCheckingSkips() ? filed.ask() : null;
                    if (answer == null || !mods.contains(answer)) {
                        continue;
                    }
                    LOGGER.error("[Hotwire] a take filed under {} was {}'s, in a {}", filed.getCandidates(), answer,
                            container == NOWHERE ? "place of no collection" : describe(container));
                }

                if (filed.isCollected() && container != NOWHERE && ofRemoval.test(container)) {
                    continue;
                }

                owner = filed.getCandidates() != null && filed.getCandidates().size() == 1 && !isCheckingSkips()
                        ? filed.getCandidates().iterator().next() : filed.ask();
                if (owner == null) {
                    if (isCheckingSkips()) {
                        LOGGER.info("[Hotwire] a take filed under {} had no owner when asked, in a {}",
                                filed.getCandidates(),
                                container == NOWHERE ? "place of no collection" : describe(container));
                    }
                    continue;
                }
            }
            if (take instanceof NotedTake filed) {
                filed.askAhead();
            }
            takes.add(take);
            where.add(container);
            owners.add(owner);
            if (container != NOWHERE) {
                prints.computeIfAbsent(container, Fingerprints::of);
            }
        }

        Set<Object> moved = Collections.newSetFromMap(new IdentityHashMap<>());
        prints.forEach((container, print) -> {
            long looked = lookPrints.applyAsLong(container);
            if (looked != Fingerprints.UNKNOWN && looked != print) {
                moved.add(container);
            }
        });
        return new Answers(takes, where, owners, prints, moved);
    }

    private static volatile Set<String> leaving = Set.of();

    static Set<Object> applyPrepared(Answers prepared, Collection<String> mods, Function<Object, String> reachedFrom) {
        return runInOneSwitch(() -> applyPreparedNow(prepared, mods, reachedFrom));
    }

    private static final ThreadLocal<@Nullable IdentityHashMap<List<?>, Boolean>> EMPTY_PLACES = new ThreadLocal<>();

    static <T> T runInOneSwitch(Supplier<T> work) {
        EMPTY_PLACES.set(new IdentityHashMap<>());
        try {
            return work.get();
        } finally {
            EMPTY_PLACES.remove();
        }
    }

    private static Set<Object> applyPreparedNow(Answers prepared, Collection<String> mods,
            Function<Object, String> reachedFrom) {
        leaving = Set.copyOf(mods);
        IdentityHashMap<Object, Boolean> changed = new IdentityHashMap<>();
        prepared.movedSinceLook().forEach(container -> changed.put(container, true));
        prepared.prints().forEach((container, print) -> {
            if (Fingerprints.of(container) != print) {
                changed.put(container, true);
            }
        });
        int failed = 0;
        int unchanged = 0;
        int askedAgain = 0;
        Set<String> unchangedKinds = new TreeSet<>();
        @Nullable RuntimeException first = null;

        String firstIn = "";
        IdentityHashMap<Object, long[]> spent = new IdentityHashMap<>();

        Set<Object> fixed = Collections.newSetFromMap(new IdentityHashMap<>());
        long began = System.nanoTime();
        for (int at = 0; at < prepared.takes().size(); at++) {
            Runnable take = prepared.takes().get(at);
            Object container = prepared.containers().get(at);
            if (fixed.contains(container)) {
                unchanged++;
                continue;
            }
            String owner = prepared.owners().get(at);
            long before = System.nanoTime();
            try {
                if (take instanceof NotedTake filed) {
                    if (changed.containsKey(container)) {
                        askedAgain++;
                        owner = filed.ask();
                        if (owner == null) {
                            continue;
                        }
                    }
                    filed.take(owner);
                } else {
                    take.run();
                }
            } catch (UnsupportedOperationException | IllegalStateException e) {
                unchanged++;
                if (e instanceof UnsupportedOperationException) {
                    fixed.add(container);
                }
                StackTraceElement top = e.getStackTrace().length == 0 ? null : e.getStackTrace()[0];

                unchangedKinds.add((top == null ? e.toString() : top.getClassName()) + " (" + describe(container)
                        + " from " + reachedFrom.apply(container) + ", " + owner + "'s)");
            } catch (RuntimeException e) {
                failed++;
                if (first == null) {
                    first = e;
                    firstIn = describe(container) + " from " + reachedFrom.apply(container) + ", " + owner + "'s";
                }
            }
            long[] sum = spent.computeIfAbsent(container, any -> new long[3]);
            long took = System.nanoTime() - before;
            sum[0] += took;
            sum[1]++;
            sum[2] = Math.max(sum[2], took);
        }
        if (askedAgain > 0 || !changed.isEmpty()) {
            LOGGER.info("[Hotwire] {} collections changed since the look ({} before the asks) and are read again in the"
                    + " hold; {} takes asked again", changed.size(), prepared.movedSinceLook().size(), askedAgain);
        }
        if ((System.nanoTime() - began) / 1_000_000 >= SLOW_MILLIS) {
            LOGGER.info("[Hotwire] the noted takes spent the most time in {}", spent.entrySet().stream()
                    .sorted(Comparator.comparingLong((Map.Entry<Object, long[]> entry) -> entry.getValue()[0])
                            .reversed())
                    .limit(6)
                    .map(entry -> entry.getValue()[0] / 1_000_000 + " ms, " + entry.getValue()[1]
                            + " takes (the slowest " + entry.getValue()[2] / 1_000_000 + " ms) in "
                            + describe(entry.getKey()) + " from " + reachedFrom.apply(entry.getKey()))
                    .toList());
        }
        long millis = (System.nanoTime() - began) / 1_000_000;
        if (millis >= SLOW_MILLIS) {
            LOGGER.info("[Hotwire] {} takes the look noted were run for {} in {} ms", prepared.takes().size(), mods,
                    millis);
        }
        if (first != null) {
            LOGGER.error("[Hotwire] {} of {} noted removals failed, the first in {}; the rest were done", failed,
                    prepared.takes().size(), firstIn, first);
        }
        if (unchanged > 0) {
            LOGGER.info("[Hotwire] {} noted removals for {} met collections that cannot change: {}", unchanged, mods,
                    unchangedKinds);
        }
        Set<Object> moved = Collections.newSetFromMap(new IdentityHashMap<>());
        moved.addAll(changed.keySet());
        leaving = Set.of();
        return moved;
    }

    static String describe(Object container) {
        String size = switch (container) {
            case Collection<?> items -> " of " + items.size();

            case Map<?, ?> map when !map.isEmpty() && !GuavaCaches.isCache(map) -> " of " + map.size() + " ("
                    + describeEntry(map.entrySet().iterator().next()) + ")";
            case Map<?, ?> map -> " of " + map.size();
            case Object[] array -> " of " + array.length;
            default -> "";
        };
        return container.getClass().getSimpleName() + size;
    }

    private static String describeEntry(Map.Entry<?, ?> entry) {
        Object key = entry.getKey();
        Object value = entry.getValue();
        return (key == null ? "null" : key.getClass().getName()) + " to "
                + (value == null ? "null" : value.getClass().getName());
    }

    private static final boolean CHECKING_SKIPS = Flags.CHECK_SKIPS;

    static boolean isCheckingSkips() {
        return CHECKING_SKIPS;
    }

    @SuppressWarnings("ReferenceEquality")
    static void takeOrUnwrapInList(List<Object> items, Object item, String mod, List<Removal> out) {
        String listOf = Owners.findModOrShipper(items.getClass());
        if (mod.equals(listOf) || (listOf != null && leaving.contains(listOf))) {
            LOGGER.debug("[Hotwire] {} stays in {}'s own {}: the list goes with the mod", item.getClass().getName(),
                    mod, items.getClass().getName());
            return;
        }

        Object inner = isByPlace(items) ? findWrappedValue(item, mod) : null;
        if (inner == null) {
            takeFromList(items, item, out);
            return;
        }

        int index = items.size();
        for (ListIterator<Object> walk = items.listIterator(index); walk.hasPrevious();) {
            index--;
            if (walk.previous() == item) {
                walk.set(inner);
                out.add(new Removal.InListPlace(items, index, item, inner));
                LOGGER.info("[Hotwire] {} gave way to {} in {}", item.getClass().getName(), inner.getClass().getName(),
                        items.getClass().getName());
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static void takeFromList(List<Object> items, Object item, List<Removal> out) {
        int index = items.size();
        for (ListIterator<Object> walk = items.listIterator(index); walk.hasPrevious();) {
            index--;
            if (walk.previous() == item) {
                boolean inPlace = hasEmptyPlace(items);
                Object game = Games.getNow().getTables().findGameDefault(items, index);
                if (game != null) {
                    items.set(index, game);
                    out.add(new Removal.InListPlace(items, index, item, game));
                    return;
                }

                if (!inPlace && Games.getNow().getTables().isByPlace(items)) {
                    LOGGER.info("[Hotwire] {} stays in place {} of {}: the game reads it by number",
                            item.getClass().getName(), index, items.getClass().getName());
                    return;
                }
                int size = items.size();
                try {
                    if (inPlace) {
                        items.set(index, null);
                    } else {
                        items.remove(index);
                    }
                } catch (RuntimeException e) {
                    if (items.size() < size || (inPlace && items.get(index) == null)) {
                        out.add(new Removal.InList(items, index, item, inPlace));
                        LOGGER.info("[Hotwire] {} left {}, whose own listener then threw: {}",
                                item.getClass().getName(), items.getClass().getName(), e.toString());
                        return;
                    }
                    throw e;
                }
                out.add(new Removal.InList(items, index, item, inPlace));
                return;
            }
        }
    }

    private static boolean isByPlace(List<Object> items) {
        return Games.getNow().getTables().isByPlace(items) || hasEmptyPlace(items);
    }

    private static boolean hasEmptyPlace(List<Object> items) {
        IdentityHashMap<List<?>, Boolean> known = EMPTY_PLACES.get();
        if (known == null) {
            return findEmptyPlace(items);
        }
        return known.computeIfAbsent(items, list -> findEmptyPlace(items));
    }

    private static boolean findEmptyPlace(List<Object> items) {
        for (Object one : items) {
            if (one == null) {
                return true;
            }
        }
        return false;
    }

    static void changeOnItsThread(Object container, Runnable change) {
        if (GuavaCaches.isCache(container) && !Games.getNow().isOnGameThread()) {
            Games.getNow().runOnGameAndWait(change);
        } else {
            change.run();
        }
    }

    static void takeFromCollection(Collection<Object> items, Object item, List<Removal> out) {
        changeOnItsThread(items, () -> takeFromCollectionHere(items, item, out));
    }

    private static void takeFromCollectionHere(Collection<Object> items, Object item, List<Removal> out) {
        if (!items.contains(item)) {
            return;
        }
        try {
            if (items.add(item) && !(items instanceof Set<?>)) {
                items.remove(item);
            }
        } catch (UnsupportedOperationException | IllegalStateException e) {
            return;
        }
        if (items.remove(item)) {
            out.add(new Removal.InCollection(items, item));
        }
    }

    static boolean isGameEntry(@Nullable Object key, @Nullable Object value) {
        if (key == null || value == null || !isGameClass(key) || !isGameClass(value)
                || CollectionParts.findNamespaceOf(key) != null) {
            return false;
        }
        IdentityHashMap<Object, String> out = Games.getNow().findOutContent();
        return !out.containsKey(key) && !out.containsKey(value);
    }

    private static boolean isGameClass(Object item) {
        Class<?> type = item.getClass();
        String name = type.getName();
        return !type.isHidden() && !type.isRecord() && GameNames.isGame(name);
    }

    @SuppressWarnings("NullAway")
    static void takeFromMap(Map<Object, Object> entries, @Nullable Object key, @Nullable Object value,
            List<Removal> out) {
        if (CollectionParts.takesNoPut(entries)) {
            return;
        }
        changeOnItsThread(entries, () -> {
            Object game = isGameEntry(key, value) ? null : Games.getNow().getTables().findGameDefault(entries, key);
            if (game != null && entries.replace(key, value, game)) {
                out.add(new Removal.InMapValue(entries, key, value, game));
            } else if (!isGameEntry(key, value) && entries.remove(key, value)) {
                out.add(new Removal.InMap(entries, key, value));
            } else if (Games.getNow().findOutContent().containsKey(key)) {
                LOGGER.debug("[Hotwire] a {} keeps a key that left the registries: the game's own entry {}, held {},"
                        + " with that value {}", entries.getClass().getName(), isGameEntry(key, value),
                        entries.containsKey(key), entries.containsValue(value));
            }
        });
    }

    static @Nullable Object findWrappedValue(Object value, String mod) {
        Class<?>[] faces = value.getClass().getInterfaces();
        Class<?> above = findGameClassAbove(value.getClass());
        Class<?> shape = faces.length == 1 ? faces[0] : above;

        if (shape == Object.class || shape == Record.class) {
            return null;
        }
        Object inner = Lambdas.findWrapped(value, shape, mod);
        return inner == null || !shape.isInstance(inner) || (above != Object.class && !above.isInstance(inner))
                || inner instanceof Collection<?> || inner instanceof Map<?, ?>
                || !isGameOwn(inner.getClass())
                || mod.equals(Owners.findModOrShipper(inner.getClass())) ? null : inner;
    }

    private static boolean isGameOwn(Class<?> type) {
        return Owners.isGameOwn(type);
    }

    private static Class<?> findGameClassAbove(Class<?> type) {
        Class<?> above = type;

        while (above != null && !Owners.isGameOwn(above) && Owners.findModOf(above) != null
                && !"minecraft".equals(Owners.findModOf(above))) {
            above = above.getSuperclass();
        }
        return above == null ? Object.class : above;
    }

    static void replaceInMap(Map<Object, Object> entries, Object key, Object value, Object inner,
            List<Removal> out) {
        changeOnItsThread(entries, () -> {
            if (entries.replace(key, value, inner)) {
                out.add(new Removal.InMapValue(entries, key, value, inner));
                LOGGER.info("[Hotwire] {} gave way to {} under {} in {}", value.getClass().getName(),
                        inner.getClass().getName(), key, entries.getClass().getName());
            }
        });
    }

    @SuppressWarnings("ReferenceEquality")
    static void replaceInArray(Object[] array, int index, Object item, Object standIn, List<Removal> out) {
        if (array[index] == item) {
            array[index] = standIn;
            out.add(new Removal.InArray(array, index, item, standIn));
        }
    }
}
