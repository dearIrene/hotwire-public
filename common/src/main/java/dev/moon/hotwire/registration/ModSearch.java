package dev.moon.hotwire.registration;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Iterables;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.SetupHandlerStatics;
import dev.moon.hotwire.registration.SearchRows.Kind;
import dev.moon.hotwire.registration.SearchRows.Last;
import dev.moon.hotwire.registration.SearchRows.Part;
import dev.moon.hotwire.registration.SearchRows.Row;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.HoldBudgetException;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ModSearch {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModSearch.class);

    private static final int READ = 1;
    private static final int INSIDE = 4;
    private static final int INTO = 2 | INSIDE;
    private static final int FOUND = 8;

    private static final int[] UNWRAPPED = {0, 16, 16 | 32, 16 | 32 | 64};

    private static final int CHEAP = 24;

    private static final int MARK = 8;

    private static final int FEW = 16;
    private static final int BY_NAME = SearchRows.NAMED | SearchRows.OF_ANOTHER;

    private static volatile int lastMarked = 1 << 12;

    private final CollectionReferences taken;
    private final List<String> mods;
    private final ElementOwners owners;

    private final Set<Object> modelSets = CollectionParts.findModelSets();
    private final Set<Object> whole = CollectionParts.findLeftWhole();
    private final Types types;
    private final boolean contentLeft;
    private final SearchRows rows;
    private final Last item = new Last();
    private final Last key = new Last();
    private final Last value = new Last();
    private final Marks marks = new Marks(lastMarked);

    private final boolean marksEvery;
    private final Wrappers wrappers;
    private final ArrayDeque<Met> waiting = new ArrayDeque<>();
    private final List<Place> places = new ArrayList<>();
    private final List<Place> fixedPlaces = new ArrayList<>();
    private final Map<String, List<Removal>> removals = new LinkedHashMap<>();
    private final Map<String, Integer> cannotChange = new TreeMap<>();

    private @Nullable String statics;
    private @Nullable Class<?> staticsOf;
    private boolean staticsOfGame;
    private boolean inSmall;

    private int reads;
    private boolean taking;

    private boolean hasFixed;

    private @Nullable Met reading;
    private final BiConsumer<@Nullable Object, @Nullable Object> eachEntry = this::readEntry;

    ModSearch(List<String> mods, Types types, CollectionReferences taken, boolean marksEvery) {
        this.marksEvery = marksEvery;
        this.taken = taken;
        this.types = types;
        this.mods = List.copyOf(mods);
        this.whole.addAll(Games.getNow().findListsLeft(this.mods));
        IdentityHashMap<Object, String> out = Games.getNow().findOutContent();
        this.owners = new ElementOwners(this.mods, Games.getNow().getRegistered(), out, taken.reflected, this.marks);
        this.wrappers = this.owners.getWrappers();
        Set<Class<?>> ofSome = SetupHandlerStatics.findClassesHanded();
        out.forEach((one, mod) -> ofSome.add(one.getClass()));
        this.contentLeft = !out.isEmpty();
        Set<Class<?>> modelSets = new HashSet<>();
        this.modelSets.forEach(set -> modelSets.add(set.getClass()));
        this.rows = new SearchRows(this.owners, types, ofSome, modelSets, this.contentLeft);
    }

    record Types(Predicate<Class<?>> ofCollections, Set<Class<?>> ofWrappers) {
    }

    private record Met(Object container, FieldSlots.@Nullable Slot field, @Nullable Object holder,
            @Nullable Object key, boolean direct) {
    }

    private record Place(Object in, @Nullable String statics, @Nullable Class<?> of, Consumer<ModSearch> take) {
    }

    private boolean isPlain(Object container, Row row, int size) {
        if (row.kind == Kind.ARRAY) {
            return ContainerArrays.readArray(container, SearchRows.SLOT, this.rows) != 0;
        }
        boolean small = size <= CollectionReferences.WRAPPERS_IN;
        int items = row.kind == Kind.MAP ? SearchRows.KEY
                : row.kind == Kind.LIST ? small ? SearchRows.SMALL_ITEM : SearchRows.ITEM
                : small ? SearchRows.SMALL_MEMBER : SearchRows.MEMBER;
        int told = ContainerArrays.read(container, items, row.kind == Kind.MAP ? SearchRows.VALUE : 0, this.rows);

        return told != 0 && (told & BY_NAME) != BY_NAME && findSize(container) == size;
    }

    void find(Collection<Object> holders, Collection<Class<?>> statics, HandedSearch handed) {
        long began = System.nanoTime();
        holders.forEach(this::readHolder);
        long handedBegan = System.nanoTime();
        for (Object holder : handed.findHolders()) {
            this.meet(holder, this.rows.of(holder), null, null, null, false);
        }
        this.readWaiting();
        long staticsBegan = System.nanoTime();

        List<Class<?>> ofMods = new ArrayList<>();
        for (Class<?> owner : statics) {
            if (Owners.findModOf(owner) == null) {
                this.readStatics(owner);
            } else {
                ofMods.add(owner);
            }
        }
        for (Class<?> owner : ofMods) {
            this.readStatics(owner);
        }
        this.statics = null;
        lastMarked = this.marks.getCount();
        int met = this.rows.end();
        long ended = System.nanoTime();
        LOGGER.info("[Hotwire] objects of {} are in {} places, found in {} ms: {} game objects {} ms, what was handed to"
                + " {} {} ms, the statics of {} classes {} ms; {} objects of {} classes met, {}",
                this.mods.size() > 4 ? this.mods.size() + " mods" : this.mods, this.getPlaces().size(),
                (ended - began) / 1_000_000, holders.size(), (handedBegan - began) / 1_000_000, handed.consumers(),
                (staticsBegan - handedBegan) / 1_000_000, statics.size(), (ended - staticsBegan) / 1_000_000,
                this.marks.getCount(), met, this.wrappers.describe());
    }

    void take(ModSearch found, Collection<Object> given) {
        this.taking = true;
        ElementTakes.runInOneSwitch(this.mods, () -> {
            for (Place place : Iterables.concat(found.places, found.fixedPlaces)) {
                HoldBudgetException.throwIfOver();
                this.statics = place.statics();
                this.staticsOf = place.of();
                place.take().accept(this);
                this.readWaiting();
            }
            this.statics = null;
            this.staticsOf = null;
            given.forEach(this::readHolder);
        });
    }

    private void later(Object in, Consumer<ModSearch> take) {
        if (this.taking) {
            take.accept(this);
        } else {
            this.places.add(new Place(in, this.statics, this.staticsOf, take));
        }
    }

    private void last(Object in, Consumer<ModSearch> take) {
        if (this.taking) {
            take.accept(this);
        } else {
            this.fixedPlaces.add(new Place(in, this.statics, this.staticsOf, take));
        }
    }

    private void readHolder(Object holder) {
        HoldBudgetException.throwIfOver();
        Row row = this.rows.of(holder);
        if (this.isLeft(holder, row) || this.isTheirs(holder, row)) {
            return;
        }
        this.lookInto(holder, row);
        if (row.ofGame && row.kind == Kind.OBJECT) {
            this.unwrap(holder, row, LookRoots.WRAPPED_STEPS);
        }
        this.readWaiting();
    }

    private void readStatics(Class<?> owner) {
        Fields.forEachStatic(owner, this::readStatic);
        this.readWaiting();
    }

    private void readStatic(Class<?> owner, int at, Object value) {
        if (owner != this.staticsOf) {
            HoldBudgetException.throwIfOver();
            this.staticsOf = owner;
            this.staticsOfGame = GameNames.isGame(owner.getName());
            this.statics = Owners.findModOrShipper(owner);
        }
        Row row = this.rows.of(value);
        boolean ofGame = this.staticsOfGame;
        if (row.kind != Kind.OBJECT || row.multimap) {
            if (ofGame && !row.shut && value instanceof Map<?, ?> map && NamespacedMaps.isOfAny(this, map)) {
                this.later(map, search -> NamespacedMaps.removeFrom(search, map));
            }

            FieldSlots.Slot field = !row.shut && (row.multimap || row.kind == Kind.LIST)
                    ? Fields.findStatic(owner, at) : null;
            if (field != null) {
                this.meetValue(field, null, value, row, false);
            } else if (!row.multimap) {
                this.meet(value, row, null, null, null, false);
            }
            return;
        }
        if (ofGame && row.ofGame) {
            this.unwrap(value, row, LookRoots.WRAPPED_STEPS);
        }
        if (!this.isTheirs(value, row)) {
            this.lookInto(value, row);
        }
    }

    private boolean isTheirs(Object one, Row row) {
        return (row.kind != Kind.OBJECT || row.is(RowFacts.PROXY) || row.getParts().length != 0
                || row.isWrapping()) && row.isAskedAsKey() && this.owners.findOwnerAmong(one) != null;
    }

    private boolean isLeft(Object holder, Row row) {
        return row.is(RowFacts.LEFT_TO_OTHERS) || (row.modelSet && this.modelSets.contains(holder))
                || (row.isCopiedEvent() && CopiedEvents.note(holder));
    }

    private boolean meetValue(FieldSlots.Slot field, @Nullable Object holder, Object value, Row row, boolean direct) {
        if (row.kind != Kind.OBJECT) {
            if (!field.isPlainOnly()) {
                this.meet(value, row, field, holder, null, direct);
            }
            return true;
        }
        if (!row.multimap) {
            return false;
        }
        if (this.marks.add(value, READ) && this.hasTheirs((ImmutableMultimap<?, ?>) value)) {
            this.marks.add(value, FOUND);
        }
        if (this.marks.has(value, FOUND)) {
            this.last(value, search -> FixedMultimaps.removeFromField(search, field, holder));
        }
        return true;
    }

    private boolean hasTheirs(ImmutableMultimap<?, ?> multimap) {
        boolean outer = this.inSmall;
        this.inSmall = false;
        try {
            for (Object value : multimap.values()) {
                if (value != null && this.findOwner(value, this.rows.of(value, this.item)) != null) {
                    return true;
                }
            }
        } finally {
            this.inSmall = outer;
        }
        return false;
    }

    private void lookInto(Object holder, Row row) {
        if (row.is(RowFacts.PROXY)) {
            if (!this.isLeft(holder, row) && this.marks.add(holder, INTO)) {
                Object handler = Proxy.getInvocationHandler(holder);
                this.lookInto(handler, this.rows.of(handler));
            }
            return;
        }
        Part[] parts = row.getParts();
        if (parts.length == 0 || (row.shut && row.kind == Kind.OBJECT) || this.isLeft(holder, row)) {
            return;
        }
        if (this.isDone(holder, row, INTO)) {
            return;
        }
        if (row.is(RowFacts.COUNTED)) {
            if (!this.marks.add(holder, INTO)) {
                return;
            }
            this.taken.multimaps.note(holder);
        }
        int before = this.reads;
        int placesBefore = this.countPlaces();
        this.reads += parts.length;
        for (Part part : parts) {
            Object value = CollectionParts.read(part.field, holder);
            if (value == null || part.isRead(value, 0)) {
                continue;
            }
            Row held = this.rows.of(value, part);
            if (!this.meetValue(part.field, holder, value, held, true)) {
                this.lookInside(value, held);
                part.hasRead(value, 0);
            } else if (!held.fixed && !held.multimap) {
                part.hasRead(value, 0);
            }
        }
        this.finish(holder, row, INTO, before, placesBefore);
    }

    private void lookInside(Object holder, Row row) {
        if (row.is(RowFacts.NODE) || row.getHolding().length == 0 || this.isLeft(holder, row)) {
            return;
        }
        if (this.isDone(holder, row, INSIDE)) {
            return;
        }
        Part[] holding = row.getHolding();
        int before = this.reads;
        int placesBefore = this.countPlaces();
        this.reads += holding.length;
        for (Part part : holding) {
            Object value = CollectionParts.read(part.field, holder);
            if (value == null || part.isRead(value, 0)) {
                continue;
            }
            Row held = this.rows.of(value, part);
            if (this.meetValue(part.field, holder, value, held, false) && !held.fixed && !held.multimap) {
                part.hasRead(value, 0);
            }
        }
        this.finish(holder, row, INSIDE, before, placesBefore);
    }

    private int countPlaces() {
        return this.places.size() + this.fixedPlaces.size();
    }

    private boolean isDone(Object one, Row row, int what) {
        return (row.lookedUp & what) != 0 && this.marks.has(one, what);
    }

    private void finish(Object one, Row row, int what, int before, int placesBefore) {
        boolean noted = this.countPlaces() != placesBefore;
        if ((noted || this.reads - before > CHEAP) && (!this.marks.add(one, what) || noted)) {
            row.lookedUp |= what;
        }
    }

    private void meet(Object container, Row row, FieldSlots.@Nullable Slot field, @Nullable Object holder,
            @Nullable Object key, boolean direct) {
        if (row.shut || (!this.whole.isEmpty() && this.whole.contains(container))
                || (row.is(RowFacts.LAZY) && CollectionParts.isUnmade(container))) {
            return;
        }
        int size = findSize(container);

        if (size == 0 && row.mod == null && !this.marksEvery) {
            return;
        }
        if (size <= FEW && size >= 0 && !this.marksEvery && !this.taking) {
            this.reads += size;
            if (this.isPlain(container, row, size)) {
                return;
            }
        }
        this.reads += MARK;
        boolean first = this.marks.add(container, READ);
        if (!row.fixed) {
            if (first) {
                this.waiting.add(new Met(container, field, holder, key, direct));
            }
            return;
        }

        List<?> list = (List<?>) container;
        if (first && (size <= LookRoots.LARGEST || (this.contentLeft && field != null && holder == null))) {
            try {
                if (!(size > FEW && !this.taking && this.isPlain(list, row, size)) && this.hasTheirs(list)) {
                    this.marks.add(list, FOUND);
                    this.hasFixed = true;
                }
            } catch (RuntimeException e) {
                Met met = new Met(container, field, holder, key, direct);
                this.later(list, search -> search.read(met));
                return;
            }
        }
        if (this.hasFixed && this.marks.has(list, FOUND)) {
            this.last(list, search -> search.replaceFixed(list, field, holder, key));
        }
    }

    private boolean hasTheirs(List<?> list) {
        boolean outer = this.inSmall;
        this.inSmall = list.size() <= CollectionReferences.WRAPPERS_IN;
        int role = this.inSmall ? SearchRows.SMALL_ITEM : SearchRows.ITEM;
        boolean found = false;
        try {
            for (Object item : list) {
                if (item == null) {
                    continue;
                }
                Row row = this.rows.of(item, this.item);
                if (row.isPlain(role)) {
                    continue;
                }
                if (this.findOwner(item, row) != null) {
                    found = true;
                } else {
                    this.follow(item, row);
                }
            }
        } finally {
            this.inSmall = outer;
        }
        return found;
    }

    @SuppressWarnings("unchecked")
    private void replaceFixed(List<?> list, FieldSlots.@Nullable Slot field, @Nullable Object holder,
            @Nullable Object key) {
        if (field != null && field.getType().isAssignableFrom(List.class)) {
            FixedLists.removeFromField(this, field, holder);
        } else if (key != null && holder instanceof Map<?, ?> entries) {
            try {
                FixedLists.removeFromValue(this, (Map<Object, Object>) entries, key);
            } catch (UnsupportedOperationException e) {
                this.cannotChange.merge(entries.getClass().getName(), 1, Integer::sum);
            }
        } else {
            this.cannotChange.merge(list.getClass().getName(), 1, Integer::sum);
        }
    }

    private void readWaiting() {
        for (Met met = this.waiting.pollLast(); met != null; met = this.waiting.pollLast()) {
            this.read(met);
        }
    }

    private void read(Met met) {
        if (this.taking) {
            if (met.direct() && met.holder() != null) {
                this.taken.lazyFields.noteHolder(met.container(), met.holder());
            }
            CollectionParts.readChanging(met.container(), any -> this.readOnce(met),
                    this.taken::addUnreadable, this.mods);
            return;
        }
        try {
            this.readOnce(met);
        } catch (RuntimeException | LinkageError e) {
            this.note(met);
        }
    }

    private void note(Met met) {
        if (this.marks.add(met.container(), FOUND)) {
            this.later(met.container(), search -> search.read(met));
        }
    }

    @SuppressWarnings("unchecked")
    private void readOnce(Met met) {
        Object container = met.container();
        int size = sizeOf(container);
        if (size > LookRoots.LARGEST) {
            return;
        }
        Row row = this.rows.of(container);
        if (!this.taking && (size > FEW || this.marksEvery) && this.isPlain(container, row, size)) {
            return;
        }
        this.inSmall = row.kind != Kind.ARRAY && size <= CollectionReferences.WRAPPERS_IN;
        try {
            switch (row.kind) {
                case LIST -> this.readList(met, (List<Object>) container);
                case COLLECTION -> this.readCollection(met, row, (Collection<Object>) container);
                case MAP -> this.readMap(met, row, (Map<Object, Object>) container);
                case ARRAY -> this.readArray(met, (Object[]) container);
                case OBJECT -> {
                    return;
                }
            }
        } catch (UnsupportedOperationException | IllegalStateException e) {
            this.cannotChange.merge(container.getClass().getName(), 1, Integer::sum);
        }

        if (!this.taking && sizeOf(container) != size) {
            this.note(met);
        }
    }

    private static int findSize(Object container) {
        try {
            return sizeOf(container);
        } catch (LinkageError e) {
            return CollectionReferences.UNREADABLE;
        }
    }

    private static int sizeOf(Object container) {
        return container instanceof Object[] array ? array.length : CollectionReferences.sizeOf(container);
    }

    private void readList(Met met, List<Object> items) {
        if (!this.taking) {
            for (Object item : items) {
                this.readItem(met, items, item);
            }
        } else if (CollectionParts.isFixedSize(items)) {
            if (this.hasTheirs(items)) {
                this.replaceFixed(items, met.field(), met.holder(), met.key());
            }
        } else {
            List<Object> now = new ArrayList<>(items);
            for (int at = now.size() - 1; at >= 0; at--) {
                this.readItem(met, items, now.get(at));
            }
        }
    }

    private void readCollection(Met met, Row of, Collection<Object> items) {
        boolean read = this.taking || of.is(RowFacts.COPIED | RowFacts.FASTUTIL);
        for (Object item : read ? Wrappers.readItems(items) : items) {
            this.readItem(met, items, item);
        }
    }

    private void readItem(Met met, Collection<Object> items, @Nullable Object item) {
        if (item == null) {
            return;
        }
        Row row = this.rows.of(item, this.item);
        boolean inList = items instanceof List<?>;
        if (row.isPlain(inList ? this.inSmall ? SearchRows.SMALL_ITEM : SearchRows.ITEM
                : this.inSmall ? SearchRows.SMALL_MEMBER : SearchRows.MEMBER)) {
            return;
        }
        String mod = this.findOwner(item, row);
        if (mod == null) {
            if (inList) {
                this.follow(item, row);
            } else if (row.kind != Kind.OBJECT) {
                this.meet(item, row, null, null, null, false);
            }
        } else if (!this.isOwnPlain(mod, item)) {
            if (!this.taking) {
                this.note(met);
                return;
            }
            if (inList) {
                ElementTakes.takeOrUnwrapInList((List<Object>) items, item, mod, this.getRemovalsOf(mod));
            } else {
                ElementTakes.takeFromCollection(items, item, this.getRemovalsOf(mod));
            }
            if (this.staticsOf != null && !GameNames.isGame(this.staticsOf.getName())) {
                this.takeTextsBeside(this.staticsOf, items, item, this.getRemovalsOf(mod));
            }
        }
    }

    private void takeTextsBeside(Class<?> owner, Collection<Object> items, Object item, List<Removal> out) {
        for (String text : FiledTogether.findTexts(item)) {
            List<Object> beside = FiledTogether.findBeside(owner, items, text, null);
            if (!beside.isEmpty() && FiledTogether.isInNone(items, text)) {
                this.takeBeside(beside, text, null, out);
            }
        }
    }

    @SuppressWarnings({"unchecked", "ReferenceEquality"})
    private void takeBeside(List<Object> beside, Object name, @Nullable Object filed, List<Removal> out) {
        for (Object held : beside) {
            if (held instanceof Map<?, ?> others) {
                Wrappers.copyEntries((Map<Object, Object>) others).stream().filter(entry -> entry.getValue() == filed)
                        .forEach(entry -> ElementTakes.takeFromMap((Map<Object, Object>) others, entry.getKey(), filed,
                                out));
                continue;
            }
            Collection<Object> items = (Collection<Object>) held;
            ElementTakes.takeFromCollection(items, name, out);
            if (filed != null && items instanceof List<?>) {
                ElementTakes.takeFromList((List<Object>) items, filed, out);
            } else if (filed != null) {
                ElementTakes.takeFromCollection(items, filed, out);
            }
        }
    }

    private void follow(Object item, Row row) {
        if (row.kind != Kind.OBJECT) {
            this.meet(item, row, null, null, null, false);
            return;
        }
        if (row.type.isHidden() && ValueOwners.isLambda(item)) {
            for (FieldSlots.Slot field : row.getFields()) {
                Object captured = CollectionParts.read(field, item);
                if (captured != null && GameNames.isMinecraft(captured.getClass().getName())) {
                    this.lookInto(captured, this.rows.of(captured));
                }
            }
        }
        if (!row.ofAnother) {
            this.unwrap(item, row, LookRoots.WRAPPED_STEPS);
        }
    }

    private void readMap(Met met, Row of, Map<Object, Object> entries) {
        this.reading = met;
        if (this.taking) {
            Wrappers.copyEntries(entries).forEach(entry -> this.readEntry(entry.getKey(), entry.getValue()));
        } else if (of.is(RowFacts.FASTUTIL)
                && FastutilArrays.forEachHeld(entries, !of.is(RowFacts.COPIED), this.eachEntry)) {
            return;
        } else if (of.is(RowFacts.COPIED)) {
            Wrappers.forEachEntry(entries, this.eachEntry);
        } else {
            entries.forEach(this.eachEntry);
        }
    }

    @SuppressWarnings("unchecked")
    private void readEntry(@Nullable Object key, @Nullable Object value) {
        Row by = key == null ? null : this.rows.of(key, this.key);
        Row row = value == null ? null : this.rows.of(value, this.value);
        if ((by == null || !by.isAskedAsKey()) && (row == null || (row.isPlain(SearchRows.VALUE)

                && (by == null || by.type != String.class || !row.ofAnother)))) {
            return;
        }
        Met met = Objects.requireNonNull(this.reading);
        Map<Object, Object> entries = (Map<Object, Object>) met.container();
        String mod = this.findOwnerOfEntry(key, by, value, row);
        if (mod == null && value != null && row != null && row.isAskedAsKey()
                && Games.getNow().getTables().isDrawnIntoChunks(entries)) {
            mod = this.owners.findOwnerAmong(value);
        }
        if (mod != null) {
            if (value != null && this.isOwnPlain(mod, value)
                    && (key == null || ValueOwners.isPlain(key) || this.isOwnPlain(mod, key))) {
                return;
            }
            if (!this.taking) {
                this.note(met);
                return;
            }
            Object wrapped = value == null ? null : ElementTakes.findWrappedValue(value, mod);
            if (value != null && wrapped != null && key != null && !this.owners.isOut(key)) {
                ElementTakes.replaceInMap(entries, key, value, wrapped, this.getRemovalsOf(mod));
                return;
            }

            boolean named = key instanceof String && this.staticsOf != null;
            Object filed = named ? FiledTogether.findFiled(entries, value) : null;
            List<Object> beside = named ? FiledTogether.findBeside(Objects.requireNonNull(this.staticsOf), entries,
                    (String) Objects.requireNonNull(key), filed) : List.of();
            ElementTakes.takeFromMap(entries, key, value, this.getRemovalsOf(mod));
            if (!beside.isEmpty() && !entries.containsKey(key)) {
                this.takeBeside(beside, Objects.requireNonNull(key), filed, this.getRemovalsOf(mod));
            }
        } else if (value != null && row != null) {
            if (row.kind != Kind.OBJECT) {
                this.meet(value, row, null, entries, key, false);
            } else if (row.ofAnother) {
                this.lookInto(value, row);
            } else {
                this.unwrap(value, row, LookRoots.WRAPPED_STEPS);
            }
        }
    }

    private void readArray(Met met, Object[] array) {
        Class<?> slot = array.getClass().getComponentType();
        for (int at = 0; at < array.length; at++) {
            Object item = array[at];
            Row row = item == null ? null : this.rows.of(item, this.item);
            if (item == null || row == null || (!row.isAsked() && !row.isAskedAsKey())) {
                continue;
            }
            String whole = StandIns.fits(slot) ? this.owners.findWholeOwnerOfSlot(item) : null;
            String mod = whole != null ? whole : this.owners.findPartsOwnerOfSlot(item);
            if (mod == null) {
                continue;
            }
            if (!this.taking) {
                this.note(met);
                return;
            }
            Object game = whole == null ? null : Games.getNow().getTables().findGameDefault(array, at);
            Object in = game != null ? game : whole != null ? StandIns.of(slot)
                    : CollectionParts.withStandIns(mod, item);
            if (in != null) {
                ElementTakes.replaceInArray(array, at, item, in, this.getRemovalsOf(mod));
            }
        }
    }

    private @Nullable String findOwner(Object item, Row row) {
        if (this.owners.isEntryOfAnother(item)) {
            return null;
        }
        if (row.isAsked()) {
            return this.owners.findOwnerOf(item, this.inSmall);
        }

        String mod = this.inSmall && row.ofAnother ? this.wrappers.find(item, row.getTraits()) : null;
        return mod == null || this.owners.isRegistered(item) ? null : mod;
    }

    private @Nullable String findOwnerOfEntry(@Nullable Object key, @Nullable Row by, @Nullable Object value,
            @Nullable Row row) {
        if (this.owners.isEntryOfAnother(value)) {
            return null;
        }
        if ((by != null && by.isAskedAsKey()) || (row != null && (row.isAsked() || row.isAskedAsKey()))) {
            return this.owners.findOwnerOfEntry(key, value, this.inSmall);
        }
        if (value == null || row == null || !row.ofAnother) {
            return null;
        }
        String mod = this.findOwner(value, row);
        mod = mod != null ? mod : Wrappers.findNamed(key, value, this.owners.getNames());
        return mod == null || this.owners.isRegistered(value) || this.owners.isRegistered(key) ? null : mod;
    }

    private boolean isOwnPlain(String mod, Object item) {
        String statics = this.statics;
        return !this.inSmall && statics != null
                && (mod.equals(statics) || CollectionReferences.isCarrier(statics, item))
                && Fields.getRecordParts(item.getClass()).isEmpty() && !ValueOwners.isLambda(item)
                && mod.equals(Owners.findModOrShipper(item.getClass()));
    }

    private void unwrap(Object holder, Row row, int steps) {
        Part[] wrapping = row.getWrapping(steps);
        if (wrapping.length == 0 || this.isDone(holder, row, UNWRAPPED[steps])) {
            return;
        }
        int before = this.reads;
        int placesBefore = this.countPlaces();
        this.reads += wrapping.length;
        for (Part part : wrapping) {
            FieldSlots.Slot field = part.field;
            Object value = CollectionParts.read(field, holder);
            if (value == null || part.isRead(value, steps)) {
                continue;
            }
            Row held = this.rows.of(value, part);
            if (held.kind != Kind.OBJECT) {
                continue;
            }
            String mod = held.mod;
            if (mod == null) {
                if (steps > 1) {
                    this.unwrap(value, held, steps - 1);
                }
                part.hasRead(value, steps);
            } else if (this.owners.isAmong(mod) && !ValueOwners.isPlain(value)) {
                Object inner = ElementTakes.findWrappedValue(value, mod);
                if (inner != null && field.getType().isInstance(inner)) {
                    this.later(holder, search -> search.unwrapField(holder, field, value, inner, mod));
                }
            }
        }
        this.finish(holder, row, UNWRAPPED[steps], before, placesBefore);
    }

    @SuppressWarnings("ReferenceEquality")
    private void unwrapField(Object holder, FieldSlots.Slot field, Object value, Object inner, String mod) {
        if (CollectionParts.read(field, holder) != value) {
            return;
        }
        try {
            this.getWriter().write(field, holder, inner);
            this.getRemovalsOf(mod).add(new Removal.InField(holder, field, value, inner, this.getWriter()));
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.info("[Hotwire] {}.{} keeps {}'s object: {}", holder.getClass().getName(), field.getName(), mod,
                    e.toString());
        }
    }

    Types getTypes() {
        return this.types;
    }

    boolean hasRead(Object collection) {
        return this.marks.has(collection, READ);
    }

    List<Object> getPlaces() {
        return Stream.concat(this.places.stream(), this.fixedPlaces.stream()).map(Place::in).toList();
    }

    Map<String, List<Removal>> getRemovals() {
        return this.removals;
    }

    Map<String, Integer> getUnchangeable() {
        return this.cannotChange;
    }

    ElementOwners getOwners() {
        return this.owners;
    }

    List<String> getMods() {
        return this.mods;
    }

    boolean isInSmall() {
        return this.inSmall;
    }

    void setInSmall(boolean small) {
        this.inSmall = small;
    }

    List<Removal> getRemovalsOf(String mod) {
        return this.removals.computeIfAbsent(mod, any -> new ArrayList<>());
    }

    StaticRecomputer.Writer getWriter() {
        return this.taken.writer;
    }

    FixedLists.FirstLists getFirstLists() {
        return this.taken.firstLists;
    }
}
