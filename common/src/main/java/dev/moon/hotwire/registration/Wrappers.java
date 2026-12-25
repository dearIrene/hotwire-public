package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.seam.Game;
import java.lang.reflect.Modifier;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

public final class Wrappers {
    private static final int ELEMENTS = 64;

    private static final int NONE_OPEN = Integer.MAX_VALUE;

    private static final int BUDGET = 10_000;

    private static final int NEAR_STEPS = 2;

    private static final int STEPS = 10;
    private static final FieldSlots.Slot[] NO_FIELDS = {};
    private static final Lead[] NO_LEADS = {};

    private static final int CHEAP = 6;

    private static final int WORTH = 8;

    private enum Kind { OBJECT, COLLECTION, MAP, ARRAY }

    private final List<String> mods;
    private final Map<String, Integer> ranks;

    private final IdentityHashMap<Class<?>, Traits> traits = new IdentityHashMap<>();

    private final Marks marks;

    private final @Nullable Object[] open = new Object[LookRoots.WRAPPER_STEPS];

    private IdentityHashMap<Object, Integer> closed = new IdentityHashMap<>();

    private final List<ArrayList<@Nullable Object>> held = new ArrayList<>();

    private @Nullable Set<String> targets;

    private final Map<@Nullable String, Set<Object>> kept = new HashMap<>();

    private int asked;
    private long lookedAt;
    private int overBudget;
    private int budget;
    private boolean ranOut;

    private boolean passedOwn;

    private int steps = LookRoots.WRAPPER_STEPS;

    private boolean reached;

    private @Nullable Object barren;

    private @Nullable String reachedMod;
    private boolean isOfTwo;

    Wrappers(List<String> mods, Marks marks) {
        this.mods = mods;
        this.ranks = findRanks(mods);
        this.marks = marks;
        for (int at = 0; at <= LookRoots.WRAPPER_STEPS; at++) {
            this.held.add(new ArrayList<>());
        }
    }

    private static final class Lead {
        private final FieldSlots.Slot field;
        private @Nullable Traits held;

        private @Nullable Object barren;
        private int barrenSteps;

        Lead(FieldSlots.Slot field) {
            this.field = field;
        }
    }

    final class Traits {
        private final Class<?> type;
        private final Kind kind;

        private final @Nullable String owner;

        private final boolean named;
        private final boolean hidden;

        private final boolean shut;

        private boolean nothing;

        private final boolean tells;

        private final boolean lazy;

        private final boolean cache;
        private final boolean fastutil;

        private Lead @Nullable [] fields;
        private Lead[] ofItself = NO_LEADS;
        private FieldSlots.Slot[] captured = NO_FIELDS;
        private boolean madeByThem;
        private boolean asked;

        private int seen;
        private int barren;

        Traits(Class<?> type) {
            boolean constant = Enum.class.isAssignableFrom(type);
            boolean plain = constant || type == Class.class || type == String.class || type == Boolean.class
                    || type == Character.class || Number.class.isAssignableFrom(type);

            String mod = Owners.findModOf(constant && !type.isEnum() ? type.getSuperclass() : type);
            boolean theirs = mod != null && Wrappers.this.ranks.containsKey(mod);
            this.type = type;
            this.kind = Collection.class.isAssignableFrom(type) ? Kind.COLLECTION
                    : Map.class.isAssignableFrom(type) ? Kind.MAP
                    : Object[].class.isAssignableFrom(type) ? Kind.ARRAY : Kind.OBJECT;
            this.owner = theirs && (constant || !plain) ? mod : null;
            this.named = !plain && ClassKinds.isClass(type, Game.ID | Game.KEY);
            this.hidden = !plain && type.isHidden();
            this.shut = plain || (this.kind == Kind.OBJECT ? !isOfAMod(type)
                    : (this.kind == Kind.MAP && mod != null) || Owners.isRecordedMod(mod));
            this.nothing = this.shut && this.owner == null && !this.named && !this.hidden;
            this.tells = theirs || this.named || this.hidden || type == Class.class;
            this.lazy = !this.shut && this.kind != Kind.OBJECT && CollectionParts.isLazy(type);
            this.cache = this.kind != Kind.OBJECT && GuavaCaches.isCacheType(type);
            this.fastutil = this.kind != Kind.OBJECT && FastutilArrays.isReadType(type);
        }

        boolean isAsked() {
            this.findFields();
            return this.asked;
        }

        private Lead[] findFields() {
            Lead[] known = this.fields;
            if (known != null) {
                return known;
            }
            List<Lead> leading = new ArrayList<>();
            List<Lead> ofItself = new ArrayList<>();
            List<FieldSlots.Slot> all = Fields.getReferenceFields(this.type, false);
            for (FieldSlots.Slot field : all) {
                if (this.shut || this.kind != Kind.OBJECT || field.isPlainOnly()
                        || leadsNowhere(field.getType()) || isAddedByTheirMixin(field) || isLastScreen(field)) {
                    continue;
                }
                Lead lead = new Lead(field);
                leading.add(lead);
                if (!Collection.class.isAssignableFrom(field.getType())
                        && !Map.class.isAssignableFrom(field.getType())) {
                    ofItself.add(lead);
                }
            }
            if (this.hidden) {
                this.captured = Fields.getDeclared(this.type).stream().filter(field -> !field.isStatic()
                        && !field.getType().isPrimitive()).toArray(FieldSlots.Slot[]::new);
                String made = ValueOwners.findLambdaOwner(this.type);
                this.madeByThem = made != null && Wrappers.this.ranks.containsKey(made);
            }
            this.ofItself = ofItself.toArray(NO_LEADS);
            this.asked = !all.isEmpty() && isOfAnotherMod(this.type) && (this.owner != null || this.named || this.hidden
                    || (!this.shut && (this.kind != Kind.OBJECT || !ofItself.isEmpty())));
            known = leading.toArray(NO_LEADS);
            this.fields = known;

            this.nothing |= this.kind == Kind.OBJECT && this.owner == null && !this.named && !this.madeByThem
                    && this.captured.length == 0 && known.length == 0;
            return known;
        }
    }

    Traits traitsOf(Class<?> type) {
        Traits known = this.traits.get(type);
        if (known == null) {
            known = new Traits(type);
            this.traits.put(type, known);
        }
        return known;
    }

    private Traits traitsOf(Object inside, Lead at) {
        Traits held = at.held;
        if (held == null || held.type != inside.getClass()) {
            held = this.traitsOf(inside.getClass());
            at.held = held;
        }
        return held;
    }

    private boolean leadsNowhere(Class<?> declared) {
        Class<?> held = declared;
        while (held.isArray()) {
            held = held.getComponentType();
        }
        return held.isPrimitive() || held == Number.class
                || ((held.isEnum() || Modifier.isFinal(held.getModifiers())) && this.traitsOf(held).nothing);
    }

    @Nullable String find(Object item) {
        return this.find(item, this.traitsOf(item.getClass()));
    }

    @Nullable String find(Object item, Traits of) {
        if (!of.isAsked()) {
            return null;
        }

        if (this.closed.size() > ELEMENTS) {
            this.closed = new IdentityHashMap<>();
        } else if (!this.closed.isEmpty()) {
            this.closed.clear();
        }
        this.asked++;
        this.reachedMod = null;
        this.isOfTwo = false;
        this.budget = BUDGET;
        this.ranOut = false;
        this.passedOwn = false;
        this.reach(item, of, 0);
        String found = !this.ranOut && this.reached ? this.reachedMod : null;
        if (this.ranOut) {
            this.overBudget++;
            this.marks.add(item, Marks.barren(this.steps));
            of.barren = Math.max(of.barren, of.seen);
        }
        return found;
    }

    @Nullable String findNear(Object item) {
        this.steps = NEAR_STEPS;
        try {
            return this.find(item);
        } finally {
            this.steps = LookRoots.WRAPPER_STEPS;
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private int reach(Object value, Traits of, int place) {
        this.reached = false;
        if (of.nothing) {
            return NONE_OPEN;
        }
        int further = this.steps - place;
        String owner = of.owner;

        if (owner == null && !of.shut && of.barren > 0 && of.barren * WORTH >= of.seen) {
            if (this.marks.has(value, Marks.barren(further))) {
                this.barren = value;
                return NONE_OPEN;
            }
        }
        if (owner == null && (of.named || of.hidden)) {
            owner = this.findOwner(value, of);
        }
        if (owner != null) {
            this.reached = this.reachedMod == null || owner.equals(this.reachedMod);
            this.isOfTwo |= !this.reached;
            this.reachedMod = this.reached ? owner : this.reachedMod;
            return NONE_OPEN;
        }
        if (of.shut) {
            return NONE_OPEN;
        }
        for (int at = 0; at < place; at++) {
            if (this.open[at] == value) {
                return at;
            }
        }
        if (further <= 0) {
            return NONE_OPEN;
        }

        Integer known = this.closed.isEmpty() ? null : this.closed.get(value);
        if (known != null && known % STEPS >= further) {
            int rested = known / STEPS;
            return rested < place ? rested : NONE_OPEN;
        }
        if (this.budget <= 0) {
            this.ranOut = true;
            return NONE_OPEN;
        }
        of.seen++;
        String was = this.reachedMod;
        int left = this.budget;
        long before = this.lookedAt++;
        this.budget = known == null ? left - 1 : left;
        this.open[place] = value;
        int rests = of.kind == Kind.OBJECT ? this.reachThroughAField(value, of, place + 1)
                : this.reachThroughAll(value, of, place + 1);
        if (this.reached) {
            if (of.kind != Kind.OBJECT || !this.isKept(value)) {
                return NONE_OPEN;
            }
            this.reached = false;
            this.reachedMod = was;
            rests = NONE_OPEN;
        }
        boolean forGood = rests >= place;
        if (this.lookedAt - before <= CHEAP && !this.ranOut) {
            this.budget = left;
        } else if (forGood && !this.isOfTwo && (place > 0 || !this.passedOwn)) {
            of.barren += this.marks.add(value, Marks.barren(further)) ? 1 : WORTH;
            this.barren = value;
        } else {
            this.closed.put(value, (forGood ? LookRoots.WRAPPER_STEPS : rests) * STEPS + further);
        }
        return forGood ? NONE_OPEN : rests;
    }

    static boolean isLastScreen(FieldSlots.Slot field) {
        return ClassKinds.isClass(field.getType(), Game.SCREEN) && GameNames.isGame(field.getType().getName());
    }

    boolean isKept(Object value) {
        return this.kept.computeIfAbsent(Owners.findModOrShipper(value.getClass()), any -> {
            Set<Object> found = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Class<?> keeper : keepersOf.apply(value.getClass())) {
                Fields.forEachStatic(keeper, (owner, at, one) -> {
                    if (isOfAMod(one)) {
                        found.add(one);
                    }
                });
            }
            return found;
        }).contains(value);
    }

    private static volatile Function<Class<?>, Collection<Class<?>>> keepersOf = type -> List.of();

    static void readKeepersWith(Function<Class<?>, Collection<Class<?>>> keepers) {
        keepersOf = keepers;
    }

    private @Nullable String findOwner(Object value, Traits of) {
        if (of.named) {
            String id = ValueOwners.findIdOwner(value);
            return id != null && this.ranks.containsKey(id) ? id : null;
        }
        of.findFields();
        boolean told = of.madeByThem;
        for (int at = 0; at < of.captured.length && !told; at++) {
            Object part = CollectionParts.read(of.captured[at], value);
            told = part != null && this.traitsOf(part.getClass()).tells;
        }
        for (int at = 0; at < this.mods.size() && told; at++) {
            String mod = this.mods.get(at);
            if (ValueOwners.isOwnedBy(mod, value) || ValueOwners.forwardsTo(mod, value)) {
                return mod;
            }
        }
        return null;
    }

    private int reachThroughAll(Object value, Traits of, int place) {
        String was = this.reachedMod;
        try {
            List<? extends @Nullable Object> items = this.listItems(value, of, place);
            for (int at = 0; at < items.size(); at++) {
                Object one = items.get(at);
                this.reached = false;
                int rests = one == null ? NONE_OPEN : this.reach(one, this.traitsOf(one.getClass()), place);
                if (!this.reached) {
                    this.reachedMod = was;
                    return rests;
                }

                if (!this.closed.isEmpty()) {
                    this.closed.clear();
                }
            }
            return NONE_OPEN;
        } catch (RuntimeException | LinkageError e) {
            this.reached = false;
            this.reachedMod = was;
            return NONE_OPEN;
        }
    }

    private List<? extends @Nullable Object> listItems(Object value, Traits of, int place) {
        if (value instanceof @Nullable Object[] array) {
            return array.length > ELEMENTS ? List.of() : Arrays.asList(array);
        }
        if (of.lazy && CollectionParts.isUnmade(value)) {
            return List.of();
        }

        if (of.cache) {
            List<Object> read = GuavaCaches.readItems(value);
            return read == null || read.size() > ELEMENTS ? List.of() : read;
        }
        int size = value instanceof Map<?, ?> map ? map.size() : ((Collection<?>) value).size();
        if (size == 0 || size > ELEMENTS) {
            return List.of();
        }
        if (value instanceof List<?> list && value instanceof RandomAccess) {
            return list;
        }
        ArrayList<@Nullable Object> items = this.held.get(place);
        items.clear();
        if (!of.fastutil || !FastutilArrays.forEachObject(value, items::add)) {
            if (value instanceof Map<?, ?> map) {
                map.forEach((key, one) -> items.add(one));
            } else {
                ((Collection<?>) value).forEach(items::add);
            }
        }
        return items;
    }

    @SuppressWarnings("ReferenceEquality")
    private int reachThroughAField(Object value, Traits of, int place) {
        int rests = NONE_OPEN;
        Lead[] fields = of.findFields();
        for (Lead lead : place == 1 ? of.ofItself : fields) {
            try {
                Object inside = lead.field.get(value);
                Traits held = inside == null ? null : this.traitsOf(inside, lead);
                if (inside == null || held == null) {
                    continue;
                }
                if (place == 1 && (held.kind == Kind.COLLECTION || held.kind == Kind.MAP)) {
                    this.passedOwn = true;
                    continue;
                }
                if (inside == lead.barren && lead.barrenSteps >= this.steps - place) {
                    continue;
                }
                this.barren = null;
                rests = Math.min(rests, this.reach(inside, held, place));
                if (this.reached) {
                    return NONE_OPEN;
                }
                if (this.barren == inside) {
                    lead.barren = inside;
                    lead.barrenSteps = this.steps - place;
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            }
        }
        this.reached = false;
        return rests;
    }

    private static volatile Function<String, Set<String>> targetsOf = mod -> Set.of();

    static void readTargetsWith(Function<String, Set<String>> targets) {
        targetsOf = targets;
    }

    private boolean isAddedByTheirMixin(FieldSlots.Slot field) {
        String mod = Owners.findModOf(field.getType());
        if (mod == null || !this.ranks.containsKey(mod)) {
            return false;
        }
        Set<String> all = this.targets;
        if (all == null) {
            all = new HashSet<>();
            for (String one : this.mods) {
                all.addAll(targetsOf.apply(one));
            }
            this.targets = all;
        }
        return all.contains(Type.getInternalName(field.getDeclaringClass()));
    }

    private record ModRanks(List<String> mods, Map<String, Integer> ranks) {
    }

    private static volatile ModRanks ranked = new ModRanks(List.of(), Map.of());

    @SuppressWarnings("ReferenceEquality")
    static Map<String, Integer> findRanks(List<String> mods) {
        ModRanks now = ranked;
        if (now.mods() != mods) {
            Map<String, Integer> ranks = new HashMap<>();
            for (int at = 0; at < mods.size(); at++) {
                ranks.putIfAbsent(mods.get(at), at);
            }
            now = new ModRanks(mods, ranks);
            ranked = now;
        }
        return now.ranks();
    }

    static @Nullable String findFirstAmong(Set<String> found, List<String> mods) {
        Map<String, Integer> ranks = findRanks(mods);
        String first = null;
        int at = Integer.MAX_VALUE;
        for (String mod : found) {
            Integer rank = ranks.get(mod);
            if (rank != null && rank < at) {
                first = mod;
                at = rank;
            }
        }
        return first;
    }

    static @Nullable String findNamed(@Nullable Object key, @Nullable Object value, ModNames names) {
        if (!(key instanceof String name) || value == null || ValueOwners.isPlain(value)) {
            return null;
        }
        return isOfAnotherMod(value.getClass()) ? names.find(name) : null;
    }

    static boolean isOfAnotherMod(Class<?> type) {
        String mod = Owners.findModOf(type);
        return mod == null ? Owners.findShippedBy(type) != null
                : Owners.isRecordedMod(mod) || Owners.isLibrary(mod);
    }

    static boolean isLookedInto(Object value) {
        String name = value.getClass().getName();
        return !name.startsWith("java.") && !name.startsWith("javax.") && !name.startsWith("jdk.");
    }

    static @Nullable String findWhollyOwner(Object item) {
        List<FieldSlots.Slot> parts = Fields.getRecordParts(item.getClass());
        String owner = null;
        try {
            for (int at = 0; at < parts.size(); at++) {
                FieldSlots.Slot field = parts.get(at);
                if (field.getType().isPrimitive()) {
                    continue;
                }
                Object part = field.get(item);
                if (part == null || ValueOwners.isPlain(part)) {
                    continue;
                }
                String of = ValueOwners.findOwnerOfValue(part);
                if (of == null) {
                    of = ValueOwners.findForwardedTo(part);
                }
                if (of == null || (owner != null && !owner.equals(of))) {
                    return null;
                }
                owner = of;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
        return owner;
    }

    static @Nullable Object findFirstPart(Object item) {
        try {
            List<FieldSlots.Slot> parts = Fields.getRecordParts(item.getClass());
            for (int at = 0; at < parts.size(); at++) {
                FieldSlots.Slot field = parts.get(at);
                if (field.getType().isPrimitive()) {
                    continue;
                }
                Object part = field.get(item);
                if (part != null && !ValueOwners.isPlain(part)) {
                    return part;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
        return null;
    }

    static Set<String> findWhollyOfAll(Object item) {
        List<FieldSlots.Slot> parts = Fields.getRecordParts(item.getClass());
        Set<String> common = null;
        try {
            for (FieldSlots.Slot field : parts) {
                if (field.getType().isPrimitive()) {
                    continue;
                }
                Object part = field.get(item);
                if (part == null || ValueOwners.isPlain(part)) {
                    continue;
                }
                Set<String> owners = new HashSet<>();
                ValueOwners.addOwners(part, owners);
                owners.addAll(ValueOwners.findForwardedToAll(part));
                if (common == null) {
                    common = owners;
                } else {
                    common.retainAll(owners);
                }
                if (common.isEmpty()) {
                    return new HashSet<>();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return new HashSet<>();
        }
        return common == null ? new HashSet<>() : common;
    }

    static List<Map.Entry<Object, Object>> copyEntries(Map<Object, Object> map) {
        if (GuavaCaches.isCache(map)) {
            List<Map.Entry<Object, Object>> entries = GuavaCaches.readEntries(map);
            return entries == null ? List.of() : new ArrayList<>(entries);
        }
        boolean makesValues = makesValues(map);
        List<Map.Entry<Object, Object>> pairs = new ArrayList<>(map.size());

        if (map instanceof EnumMap<?, ?> byConstant) {
            for (Object key : byConstant.keySet()) {
                pairs.add(new AbstractMap.SimpleEntry<>(key, map.get(key)));
            }
            return pairs;
        }

        if (!makesValues && FastutilArrays.forEachEntry(map,
                (key, value) -> pairs.add(new AbstractMap.SimpleEntry<>(key, value)))) {
            return pairs;
        }
        try {
            for (Map.Entry<Object, Object> entry : map.entrySet()) {
                Object value = null;
                if (!makesValues) {
                    try {
                        value = entry.getValue();
                    } catch (RuntimeException e) {
                    }
                }
                pairs.add(new AbstractMap.SimpleEntry<>(entry.getKey(), value));
            }
        } catch (RuntimeException e) {
            if (!makesValues) {
                throw e;
            }
        }
        return pairs;
    }

    static void forEachEntry(Map<Object, Object> map, BiConsumer<@Nullable Object, @Nullable Object> each) {
        if (GuavaCaches.isCache(map)) {
            copyEntries(map).forEach(entry -> each.accept(entry.getKey(), entry.getValue()));
        } else if (makesValues(map)) {
            Iterator<Object> keys = map.keySet().iterator();
            while (true) {
                Object key;
                try {
                    if (!keys.hasNext()) {
                        return;
                    }
                    key = keys.next();
                } catch (RuntimeException e) {
                    return;
                }
                each.accept(key, null);
            }
        } else if (map instanceof EnumMap<?, ?>) {
            for (Object key : map.keySet()) {
                each.accept(key, map.get(key));
            }
        } else if (!FastutilArrays.forEachEntry(map, each)) {
            map.forEach(each);
        }
    }

    static boolean makesValues(Map<?, ?> map) {
        return Owners.findModOf(map.getClass()) != null;
    }

    public static Collection<?> readValuesBut(Map<?, ?> map, Predicate<Object> leftOut) {
        if (makesValues(map) || GuavaCaches.isCache(map)) {
            return readValues(map);
        }
        try {
            List<Object> values = new ArrayList<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null || !leftOut.test(entry.getKey())) {
                    values.add(entry.getValue());
                }
            }
            return values;
        } catch (RuntimeException | LinkageError refused) {
            return List.of();
        }
    }

    public static Collection<?> readValues(Map<?, ?> map) {
        if (makesValues(map)) {
            return List.of();
        }
        if (GuavaCaches.isCache(map)) {
            List<Object> values = GuavaCaches.readItems(map);
            return values == null ? List.of() : values;
        }
        List<Object> read = new ArrayList<>();
        if (FastutilArrays.forEachObject(map, read::add)) {
            return read;
        }
        try {
            return new ArrayList<>(map.values());
        } catch (RuntimeException | LinkageError refused) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> Collection<T> readItems(Collection<T> items) {
        if (GuavaCaches.isCache(items)) {
            List<Object> read = GuavaCaches.readItems(items);
            return read == null ? List.of() : (Collection<T>) read;
        }

        List<Object> read = new ArrayList<>();
        if (FastutilArrays.forEachObject(items, read::add)) {
            return (Collection<T>) read;
        }
        return new ArrayList<>(items);
    }

    String describe() {
        return this.asked + " asked whether another mod's object is there for them, " + this.lookedAt
                + " objects looked through"
                + (this.overBudget > 0 ? ", " + this.overBudget + " stopped at " + BUDGET + " objects" : "");
    }

    static boolean isOfAMod(Object value) {
        return isOfAMod(value.getClass());
    }

    static boolean isOfAMod(Class<?> type) {
        String mod = Owners.findModOf(type);
        return mod == null ? Owners.findShippedBy(type) != null
                : !mod.equals("minecraft") && !mod.equals("java");
    }
}
