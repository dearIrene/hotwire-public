package dev.moon.hotwire.registration;

import com.google.common.collect.MapMaker;
import com.google.common.collect.Sets;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.redefine.BuiltCodecs;
import dev.moon.hotwire.redefine.ClassFacts;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.FieldHolders;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.ReplacedStatics;
import dev.moon.hotwire.redefine.SetupHandlerStatics;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.redefine.WrappedReads;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.SwitchTimes;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FieldReferences implements BuiltCodecs.Loaded {
    private final FieldGiveBacks fieldGiveBacks = new FieldGiveBacks(this);

    private static final long REFRESH_DELAY_MILLIS = 200;

    private static final Logger LOGGER = LoggerFactory.getLogger(FieldReferences.class);

    record Replacement(FieldSlots.Slot field, @Nullable Object holder, Object modsValue, @Nullable Object put) {
    }

    record RemainingReference(FieldSlots.Slot field, @Nullable Object holder, Object value, boolean shapes) {
    }

    private final Instrumentation instrumentation;
    final Function<String, byte @Nullable []> originalBytes;
    private final Function<String, byte @Nullable []> readOnce;
    private final Map<String, List<Replacement>> replacements = new ConcurrentHashMap<>();

    private final Set<Replacement> recomputedOnes = Collections.synchronizedSet(
            Collections.newSetFromMap(new IdentityHashMap<>()));
    private final CollectionReferences elements;

    private final Set<Field> finalsWritten = ConcurrentHashMap.newKeySet();

    private final Set<Class<?>> refusedReaders = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());
    private final AtomicBoolean refreshDue = new AtomicBoolean();
    private final LoadedCheckAnswers loadedChecks;
    private final StaticRecomputer recomputer;
    private final ClassRebuilder rebuilder;
    private final Function<String, Set<String>> mixinTargets;
    final Lambdas lambdas;
    private final Function<String, Set<String>> handedTo;
    private final LookRoots roots;
    private final ClassIndex index;
    private boolean askedForInitializedCheck;
    private @Nullable MethodHandle initializedCheck;
    private @Nullable Object unsafe;

    public FieldReferences(Instrumentation instrumentation, ClassRebuilder rebuilder,
            Function<String, byte @Nullable []> originalBytes, Function<String, byte @Nullable []> readFresh,
            Function<String, byte @Nullable []> readOnce,
            Function<String, Set<String>> mixinTargets, Function<String, Set<String>> handedTo,
            Function<String, List<String>> generatedBy) {
        this.instrumentation = instrumentation;
        this.originalBytes = originalBytes;
        this.readOnce = readOnce;
        this.mixinTargets = mixinTargets;
        Wrappers.readTargetsWith(mixinTargets);
        this.handedTo = handedTo;
        this.roots = new LookRoots(mixinTargets);
        SetupHandlerStatics.useCheck(this::isInitialized);
        this.lambdas = new Lambdas(instrumentation);
        this.index = new ClassIndex(instrumentation, rebuilder.getArrivals(), rebuilder::findLoaded,
                type -> this.findClassesUsed(type, Type.getInternalName(type)));
        Wrappers.readKeepersWith(this.index::getKeepers);
        this.rebuilder = rebuilder;
        this.recomputer = new StaticRecomputer(rebuilder, this.lambdas::findModOf, generatedBy);
        this.loadedChecks = new LoadedCheckAnswers(instrumentation, originalBytes, readFresh, this::write);
        this.elements = new CollectionReferences(this::write);
        ValueOwners.setLambdaOwners(this.lambdas::findModOf);
        ReflectedOwners.readBytesWith(readFresh);
        FieldHolders.readBytesWith(originalBytes);
    }

    public void takeOut(Collection<String> mods, Predicate<String> on) {
        WrappedReads.armFor(this.rebuilder, mods);
        this.index.catchUp();
        SwitchTimes.mark("field references: classes");
        Map<String, List<Replacement>> planned = new HashMap<>();
        Games.getNow().runOnGameAndWait(() -> planned.putAll(this.plan(mods, on)));
        SwitchTimes.mark("field references: planned");
        this.removeElements(mods, on, planned);
        SwitchTimes.mark("field references: elements");
        List<StaticRecomputer.Recomputation> recomputations = new ArrayList<>();
        mods.forEach(mod -> recomputations.addAll(this.recomputeStatics(mod, getOthers(mods, on))));
        this.followRecomputedStatics(recomputations, mods, getOthers(mods, on));
        SwitchTimes.mark("field references: statics");
        this.matchChecks(mods, true, getOthers(mods, on));
        SwitchTimes.mark("field references: loaded checks");
        this.refreshFinalReaders(mods);
    }

    public static void useMods(Supplier<List<String>> mods) {
        LookRoots.useMods(mods);
    }

    public List<Class<?>> getLoadedOf(String mod) {
        return this.index.getLoadedOf(mod);
    }

    private void matchChecks(Collection<String> mods, boolean off, Predicate<Class<?>> others) {
        ConstantPools pools = this.lambdas.open();
        this.index.catchUp();
        this.loadedChecks.readFor(mods, pools, this.index::takeNew);
        this.loadedChecks.match(mods, off, pools, others);
    }

    public int readPoolsAhead() {
        return FinalReaders.readAhead(this.instrumentation, this.lambdas.open());
    }

    public Runnable findPipelineTables(Collection<String> mods) {
        Set<String> patched = new HashSet<>();
        mods.forEach(mod -> patched.addAll(this.mixinTargets.apply(mod)));
        return PipelineTables.findFor(this.rebuilder, patched, mods);
    }

    private void refreshFinalReaders(Collection<String> leaving) {
        Set<Field> written = Set.copyOf(this.finalsWritten);

        this.finalsWritten.removeAll(written);
        FinalReaders.refresh(this.instrumentation, this.lambdas.open(), written, this.refusedReaders,
                leaving);
    }

    private List<StaticRecomputer.Recomputation> recomputeStatics(String mod, Predicate<Class<?>> others) {
        List<Replacement> made = new ArrayList<>();
        StaticRecomputer.Writer writer = this::write;
        List<StaticRecomputer.Recomputation> recomputed = this.recomputer.recompute(mod, this.mixinTargets.apply(mod),
                this.index::find, others, writer);
        recomputed.forEach(one -> made.add(new Replacement(one.field(), one.holder(), one.old(), one.made())));
        made.stream().filter(one -> one.holder() == null).forEach(this.recomputedOnes::add);
        if (!made.isEmpty()) {
            List<Replacement> all = new ArrayList<>(this.replacements.getOrDefault(mod, List.of()));
            all.addAll(made);
            this.replacements.put(mod, List.copyOf(all));
            LOGGER.info("[Hotwire] {} statics made with {}'s code were made again without it: {}", made.size(), mod,
                    made.stream().map(one -> one.field().getDeclaringClass().getSimpleName() + "."
                            + one.field().getName()).toList());
        }
        return recomputed;
    }

    public void putBackElements(Collection<String> mods) {
        this.broughtBack = this.elements.findOut(mods);
        Runnable hold = Games.getNow().hold();
        try {
            this.elements.putBack(mods);
        } finally {
            hold.run();
        }
    }

    public static List<Object> findTakenOutOfComingOn() {
        return CollectionReferences.findTakenOutOfComingOn();
    }

    public void takeLeftIn(Collection<String> back) {
        List<Object> holders = this.broughtBack;
        this.broughtBack = List.of();
        List<String> stillOff = Tripwire.findWatched().stream().filter(mod -> !back.contains(mod)).toList();
        if (stillOff.isEmpty()) {
            return;
        }
        ModSearch.Types types = this.findTypes(stillOff);
        this.useNamesOf(stillOff);
        List<Class<?>> theirs = back.stream().flatMap(mod -> this.index.getClassesOf(mod).stream()).toList();
        Runnable hold = Games.getNow().hold();
        try {
            int out = this.elements.takeFromHolders(stillOff, types, holders, theirs, () -> false);
            if (out > 0) {
                LOGGER.info("[Hotwire] {} on again could reach {} objects of mods still off", back, out);
            }
        } finally {
            hold.run();
        }
    }

    public void takeOutElementsAgain(Collection<String> mods, Predicate<String> on) {
        this.removeElements(mods, on, Map.of());
    }

    public int takeStillCalled(String mod, List<String> frames, Predicate<String> on, BooleanSupplier stale) {
        return this.takeStillCalled(mod, frames, on, stale, Set.of());
    }

    public int takeStillCalled(String mod, List<String> frames, Predicate<String> on, BooleanSupplier stale,
            Set<String> users) {
        String calledName = CalledSearch.findClassOf(frames.getFirst());

        if (calledName.equals("dev.moon.hotwire.redefine.Linker")) {
            return 0;
        }
        List<String> mods = List.of(mod);
        this.index.catchUp();
        Class<?> called = this.index.find(calledName.replace('.', '/'));
        if (called == null) {
            return 0;
        }

        Predicate<Class<?>> notUsers = type -> {
            String holder = users.isEmpty() ? null : Owners.findModOrShipper(type);
            return holder == null || !users.contains(holder);
        };
        Predicate<Class<?>> others = getOthers(mods, on).and(notUsers);

        LookRoots.Roots roots;
        Runnable hold = Games.getNow().hold();
        try {
            roots = this.roots.findNear(mod, this.index, others);
        } finally {
            hold.run();
        }
        long start = System.nanoTime();

        List<Class<?>> callers = CalledSearch.findCallers(frames, called, mod);
        Predicate<Class<?>> isCalled = CalledSearch.findMatcher(called, frames.getFirst().contains(".<init>"),
                callers);
        CalledSearch.Holders near = CalledSearch.find(isCalled, List.of(), callers);
        CalledSearch.Holders found = near.holders().isEmpty() && near.statics().isEmpty()
                ? CalledSearch.find(isCalled, roots.holders(), roots.statics()) : near;

        LOGGER.info("[Hotwire] {}'s {} was still called: {} objects and {} classes hold one, of {} looked at"
                + " ({} of them mods' own) in {} ms: {} {}",
                mod, calledName, found.holders().size(), found.statics().size(), found.looked(), found.near(),
                (System.nanoTime() - start) / 1_000_000,
                found.holders().stream().map(one -> one.getClass().getName()).distinct().limit(4).toList(),
                found.statics().stream().map(Class::getName).limit(4).toList());
        if (found.holders().isEmpty() && found.statics().isEmpty()) {
            return 0;
        }

        List<Replacement> given = new ArrayList<>();
        Games.getNow().runOnGameAndWait(() -> given.addAll(this.planFieldsOf(mod, found, others, stale)));
        hold = Games.getNow().hold();
        try {
            if (stale.getAsBoolean()) {
                return 0;
            }
            return this.putIn(mod, given) + this.elements.takeFromHolders(mods, this.findTypes(mods),
                    found.holders().stream().filter(one -> others.test(one.getClass())).toList(),
                    found.statics().stream().filter(notUsers).toList(), stale);
        } finally {
            hold.run();

            this.refreshFinalReaders(Set.of());
        }
    }

    private List<Replacement> planFieldsOf(String mod, CalledSearch.Holders found, Predicate<Class<?>> others,
            BooleanSupplier stale) {
        List<Replacement> mine = new ArrayList<>();
        List<RemainingReference> retained = new ArrayList<>();
        for (Object holder : found.holders()) {
            if (others.test(holder.getClass())) {
                this.fieldGiveBacks.giveBack(holder.getClass(), holder, mod, mine, retained, false);
            }
        }
        for (Class<?> owner : found.statics()) {
            if (others.test(owner)) {
                this.fieldGiveBacks.giveBack(owner, null, mod, mine, retained, false);
            }
        }

        if (!stale.getAsBoolean()) {
            this.readThroughWrappers(mod, retained);
            if (stale.getAsBoolean()) {
                WrappedReads.release(List.of(mod));
            }
        }
        FieldGiveBacks.checkSameAsGiven(retained, mine);
        return mine;
    }

    private void readThroughWrappers(String mod, List<RemainingReference> retained) {
        Set<Class<?>> holders = new LinkedHashSet<>();
        retained.removeIf(one -> {
            FieldSlots.Slot inner = one.holder() == null || one.shapes() ? null : findOneWrapped(one, mod);
            if (inner == null) {
                return false;
            }
            if (WrappedReads.note(one.field(), one.value().getClass(), inner, mod)) {
                holders.add(one.field().getDeclaringClass());
            }
            return true;
        });
        WrappedReads.guardRunning(this.rebuilder, holders);
    }

    @SuppressWarnings("ReferenceEquality")
    static FieldSlots.@Nullable Slot findOneWrapped(RemainingReference one, String mod) {
        if (!WrappedReads.hasKind(one.field().getType())) {
            return null;
        }
        FieldSlots.Slot same = null;
        FieldSlots.Slot fits = null;
        int sames = 0;
        int fitting = 0;
        for (FieldSlots.Slot field : Fields.getDeclared(one.value().getClass())) {
            if (field.isStatic() || !one.field().getType().isAssignableFrom(field.getType())) {
                continue;
            }
            Object inner;
            try {
                inner = field.get(one.value());
            } catch (IllegalAccessException | RuntimeException e) {
                return null;
            }
            if (inner == null || inner == one.holder() || mod.equals(Owners.findModOf(inner.getClass()))) {
                continue;
            }
            fitting++;
            fits = field;
            if (field.getType() == one.field().getType()) {
                sames++;
                same = field;
            }
        }
        if (sames == 1) {
            return same;
        }
        return fitting == 1 ? fits : null;
    }

    private volatile ClassFacts.@Nullable Kind<Set<String>> usedFacts;
    private volatile @Nullable ClassFacts usedFactsOf;

    private Set<String> findClassesUsed(Class<?> type, String internalName) {
        ClassFacts facts = Fields.findClassFacts();
        if (facts == null) {
            return this.readClassesUsed(internalName);
        }
        Set<String> used = this.findUsedFacts(facts).find(type, (one, size, crc) -> {
            byte[] bytes = this.readOnce.apply(internalName);

            return new ClassFacts.Worked<>(findUsedIn(bytes), bytes != null && ClassFacts.isOf(bytes, size, crc));
        });
        return used == null ? this.readClassesUsed(internalName) : used;
    }

    private ClassFacts.Kind<Set<String>> findUsedFacts(ClassFacts facts) {
        ClassFacts.Kind<Set<String>> kind = this.usedFacts;
        if (kind == null || this.usedFactsOf != facts) {
            synchronized (this) {
                kind = this.usedFacts;
                if (kind == null || this.usedFactsOf != facts) {
                    kind = facts.kind("classes used 2", "the classes each class's code names", ClassFacts.Source.FILE,
                            name -> name.startsWith("dev/moon/hotwire/registration/ClassFileSummary")
                                    || name.startsWith("dev/moon/hotwire/rebuild/PreMixinReads")
                                    || name.startsWith("dev/moon/hotwire/rebuild/KnotInternals"), ClassFacts.NAME_SET);
                    this.usedFacts = kind;
                    this.usedFactsOf = facts;
                }
            }
        }
        return kind;
    }

    private Set<String> readClassesUsed(String internalName) {
        return findUsedIn(this.readOnce.apply(internalName));
    }

    private static Set<String> findUsedIn(byte @Nullable [] bytes) {
        if (bytes == null) {
            return Set.of();
        }
        Set<String> used = ClassFileSummary.findClassesUsed(bytes);
        String[] names = new String[used.size()];
        int at = 0;
        for (String name : used) {
            names[at++] = name.intern();
        }
        return Set.of(names);
    }

    public void readAhead(Collection<String> mods) {
        this.index.catchUp();
        mods.forEach(this.index::getUsedBy);
        this.loadedChecks.readFor(mods, this.lambdas.open(), this.index::takeNew);
    }

    public void searchAhead(Collection<String> mods, Predicate<String> on) {
        Fields.beginSearch();
        this.learned = true;
        this.searched = this.search(mods, on, false);
        SwitchTimes.mark("search: read");
        mods.forEach(this.index::getUsedBy);
        SwitchTimes.mark("search: classes used");

        this.loadedChecks.readFor(mods, this.lambdas.open(), this.index::takeNew);
    }

    public void forgetSearch() {
        this.searched = null;
        if (this.learned) {
            this.learned = false;
            Fields.endSearch();
        }
    }

    private List<Object> broughtBack = List.of();
    private volatile @Nullable ModSearch searched;
    private volatile boolean learned;

    private ModSearch search(Collection<String> mods, Predicate<String> on, boolean marksEvery) {
        this.index.catchUp();
        this.useNamesOf(mods);
        SwitchTimes.mark("search: classes");
        LookRoots.Roots roots = this.roots.findFor(mods, this.index, Games.getNow().getEntities(),
                getOthers(mods, on));
        SwitchTimes.mark("search: roots");
        ModSearch.Types types = this.findTypes(mods);
        SwitchTimes.mark("search: types");
        return this.elements.search(List.copyOf(mods), types, roots.holders(), roots.statics(), roots.handed(),
                marksEvery);
    }

    private void useNamesOf(Collection<String> mods) {
        Map<String, String> modOfName = new HashMap<>();
        mods.forEach(mod -> this.index.getClassesOf(mod).forEach(type -> modOfName.put(type.getName(), mod)));
        this.elements.reflected.useNames(modOfName);
    }

    private ModSearch.Types findTypes(Collection<String> mods) {
        this.index.catchUp();
        Set<Class<?>> theirs = new HashSet<>();
        for (String mod : mods) {
            theirs.addAll(this.index.getClassesOf(mod));
            theirs.addAll(this.index.getClassesOf(ClassIndex.NESTED + mod));
        }
        return new ModSearch.Types(this.index::canHoldCollection, ElementTakes.findHoldersOfWrappers(theirs,
                this.index::findHiddenIn));
    }

    private void removeElements(Collection<String> mods, Predicate<String> on,
            Map<String, List<Replacement>> planned) {
        this.index.catchUp();
        this.useNamesOf(mods);
        ModSearch search = this.searched;
        this.searched = null;
        if (search == null || !search.getMods().containsAll(mods)) {
            search = this.search(mods, on, false);
            SwitchTimes.mark("elements found in the hold");
        }
        Runnable hold = Games.getNow().hold();
        try {
            planned.forEach(this::putIn);
            this.elements.takeFound(List.copyOf(mods), search, planned.values().stream().flatMap(List::stream)
                    .map(Replacement::put).filter(Objects::nonNull).toList());
        } finally {
            hold.run();
        }
    }

    public void rehash(Set<Class<?>> changed) {
        if (!changed.isEmpty()) {
            Rehash.rehashMaps(changed, Arrays.asList(LoadedClassList.of(this.instrumentation)), this::isInitialized);
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public boolean isInitialized(Class<?> type) {
        MethodHandle check = this.findShouldBeInitialized();
        if (check == null) {
            return false;
        }
        try {
            return !(boolean) check.invokeExact(type);
        } catch (Throwable e) {
            return false;
        }
    }

    private synchronized @Nullable MethodHandle findShouldBeInitialized() {
        if (!this.askedForInitializedCheck) {
            this.askedForInitializedCheck = true;
            try {
                this.instrumentation.redefineModule(Object.class.getModule(), Set.of(),
                        Map.of("jdk.internal.misc", Set.of(FieldReferences.class.getModule())), Map.of(), Set.of(),
                        Map.of());
                Class<?> type = Class.forName("jdk.internal.misc.Unsafe");

                this.unsafe = type.getMethod("getUnsafe").invoke(null);
                this.initializedCheck = MethodHandles.lookup().unreflect(type.getMethod("shouldBeInitialized",
                        Class.class)).bindTo(this.unsafe);
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.error("[Hotwire] other mods' registries are not looked into for an off mod's objects: {}",
                        e.toString());
            }
        }
        return this.initializedCheck;
    }

    private volatile Set<String> askedAhead = Set.of();

    @Override
    public List<Class<?>> findSetUp(Collection<Class<?>> own, Set<String> methods) {
        ClassLoader game = FieldReferences.class.getClassLoader();
        ConstantPools pools = methods.isEmpty() ? null : this.lambdas.open();
        Set<Class<?>> found = new LinkedHashSet<>(own);
        if (pools != null) {
            found.addAll(StaticRecomputer.findCalling(Arrays.<Class<?>>stream(LoadedClassList.of(this.instrumentation))
                    .filter(type -> Objects.equals(type.getClassLoader(), game) && !type.isHidden() && !type.isArray())
                    .toList(), methods, pools));
        }
        List<Class<?>> setUp = found.stream().filter(this::isInitialized).toList();
        LoadedClassBytes bytes = this.rebuilder.getLoadedBytes();
        try {
            bytes.read(setUp.stream().filter(type -> bytes.findKnown(type) == null).toList(), new ArrayList<>());
        } catch (RebuildException e) {
            LOGGER.info("[Hotwire] some classes that built codecs could not be read: {}", e.toString());
        }
        return setUp;
    }

    @Override
    public byte @Nullable [] findBytes(Class<?> type) {
        return this.rebuilder.getLoadedBytes().findKnown(type);
    }

    public Set<Field> findKept(Set<Field> tables, Map<String, byte[]> mixed) {
        try {
            return this.recomputer.findKept(tables, mixed, this.lambdas.open(), this.instrumentation);
        } catch (RebuildException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] whether statics to be made again have copies could not be told: {}", e.toString());
            return Set.of();
        }
    }

    public void readAhead(Set<Field> remade, Set<String> rebuilt) {
        StaticCopies.readAhead();
        this.askedAhead = remade.stream().map(FieldReferences::nameOf).collect(Collectors.toUnmodifiableSet());
        long began = System.nanoTime();
        this.recomputer.findHolders(this.askedAhead, this.lambdas.open(), this.instrumentation, type -> false, rebuilt);
        LOGGER.info("[Hotwire] the classes naming {} statics to be made again were found before the hold in {} ms",
                this.askedAhead.size(), (System.nanoTime() - began) / 1_000_000);
    }

    private static String nameOf(Field field) {
        return Type.getInternalName(field.getDeclaringClass()) + "." + field.getName();
    }

    private void followRecomputedStatics(List<StaticRecomputer.Recomputation> recomputations, Collection<String> mods,
            Predicate<Class<?>> others) {
        IdentityHashMap<Object, Object> replaced = new IdentityHashMap<>();
        Set<String> names = new HashSet<>();
        for (StaticRecomputer.Recomputation one : recomputations) {
            replaced.put(one.old(), one.made());
            names.add(StaticRecomputer.findNameRead(one));
        }
        for (ReplacedStatics.StaticWrite one : ReplacedStatics.takeWritten()) {
            replaced.put(one.old(), one.made());
            names.add(nameOf(one.field()));
        }
        if (replaced.isEmpty()) {
            return;
        }
        long began = System.nanoTime();
        Predicate<Class<?>> initialized = this::isInitialized;
        Set<Class<?>> holders = new LinkedHashSet<>();
        Set<String> ahead = this.askedAhead;
        for (Set<String> asked : Collections.disjoint(names, ahead) ? List.of(names)
                : List.of(ahead, Sets.difference(names, ahead).immutableCopy())) {
            holders.addAll(this.recomputer.findHolders(asked, this.lambdas.open(), this.instrumentation,
                    initialized.and(others)));
        }
        long found = System.nanoTime();
        List<Runnable> undo = StaticCopies.swapUnder(holders, replaced, this::write);
        if (!undo.isEmpty()) {
            ReplacedStatics.noteUndo(Set.copyOf(mods), undo);
        }
        LOGGER.info("[Hotwire] {} copies further down of {} statics made again took the new ones, under {} classes,"
                + " in {} ms ({} ms finding those classes)", undo.size(), names.size(), holders.size(),
                (System.nanoTime() - began) / 1_000_000, (found - began) / 1_000_000);
    }

    public void writeStatic(Field field, Object value) throws IllegalAccessException {
        this.write(FieldSlots.Slot.of(field), null, value);
    }

    @SuppressWarnings("ReferenceEquality")
    public void writeFinal(Field field, @Nullable Object holder, @Nullable Object value)
            throws IllegalAccessException {
        FieldSlots.Slot slot = FieldSlots.Slot.of(field);
        if (!field.getType().isPrimitive() && slot.get(holder) == value) {
            return;
        }
        this.write(slot, holder, value);
        if (this.refreshDue.compareAndSet(false, true)) {
            CompletableFuture.delayedExecutor(REFRESH_DELAY_MILLIS, TimeUnit.MILLISECONDS).execute(() -> {
                this.refreshDue.set(false);
                this.refreshFinalReaders(Set.of());
            });
        }
    }

    private void write(FieldSlots.Slot field, @Nullable Object holder, @Nullable Object value)
            throws IllegalAccessException {
        Class<?> owner = field.getDeclaringClass();
        if (!Modifier.isFinal(field.getModifiers())
                || (!field.isStatic() && !owner.isRecord() && !owner.isHidden())) {
            field.set(holder, value);
            return;
        }
        this.findShouldBeInitialized();
        Object unsafe = this.unsafe;
        if (unsafe == null) {
            throw new IllegalAccessException("the JDK will not write " + field);
        }
        Field written = FinalFields.write(unsafe, field, holder, value);

        if (!owner.isHidden()) {
            this.finalsWritten.add(written);
        }
    }

    static Predicate<Class<?>> getOthers(Collection<String> mods, Predicate<String> on) {
        Set<String> going = Set.copyOf(mods);
        return owner -> {
            String ownerMod = Owners.findModOf(owner);
            return !owner.getName().startsWith("java.") && (ownerMod == null || (!going.contains(ownerMod)
                    && !GameNames.isHotwire(ownerMod)
                    && (!Owners.isRecordedMod(ownerMod) || on.test(ownerMod))));
        };
    }

    private static void rebuildTabs(List<Replacement> changed) {
        if (changed.stream().anyMatch(one -> ClassKinds.isClass(one.field().getDeclaringClass(), Game.CREATIVE_TAB))) {
            Games.getNow().forgetCreativeTabItems();
        }
    }

    public Predicate<Object> findReached(Collection<String> mods, Predicate<String> on) {
        return this.search(mods, on, true)::hasRead;
    }

    public boolean hasRemovedFrom(String mod) {
        return this.replacements.getOrDefault(mod, List.of()).stream().anyMatch(one -> makes(one.field()))
                || this.loadedChecks.hasMadeWithout(mod);
    }

    private static boolean makes(FieldSlots.Slot field) {
        String owner = field.getDeclaringClass().getName();
        Class<?> type = field.getType();
        return !GameNames.isGame(owner) && type.isInterface()
                && Arrays.stream(type.getMethods()).filter(method -> Modifier.isAbstract(method.getModifiers()))
                        .count() == 1;
    }

    @SuppressWarnings("ReferenceEquality")
    public void putBack(Collection<String> mods) {
        Games.getNow().runOnGameAndWait(() -> mods.forEach(mod -> {
            for (Replacement one : this.replacements.getOrDefault(mod, List.of())) {
                try {
                    Object now = one.field().get(one.holder());
                    if (now == one.put() || (one.put() == null && now != null
                            && !one.modsValue().getClass().isInstance(now))) {
                        FieldGiveBacks.carry(one.put(), one.modsValue());
                        this.write(one.field(), one.holder(), one.modsValue());
                        if (this.recomputedOnes.remove(one)) {
                            this.recomputer.clearCachesBuiltFrom(one.field().getDeclaringClass(),
                                    one.field().getName());
                        }
                    }
                } catch (IllegalAccessException | RuntimeException e) {
                    LOGGER.warn("[Hotwire] {} could not be given {}'s object back", one.field(), mod, e);
                }
            }
            rebuildTabs(this.replacements.getOrDefault(mod, List.of()));
            this.replacements.getOrDefault(mod, List.of()).forEach(this.recomputedOnes::remove);
            this.replacements.remove(mod);
        }));
        this.matchChecks(mods, false, getOthers(Set.of(), id -> true));
        this.refreshFinalReaders(Set.of());
    }

    private Map<String, List<Replacement>> plan(Collection<String> mods, Predicate<String> on) {
        Predicate<Class<?>> others = getOthers(mods, on);
        Map<String, List<Replacement>> planned = new HashMap<>();

        Object game = Games.getNow().getRoot();
        List<Object> near = LookRoots.findGameObjectsBelow(game, LookRoots.GAME_STEPS);

        List<Object> deep = Fields.findBelow(game, LookRoots.PATCHED_STEPS,
                type -> GameNames.isGame(type.getName()));
        List<Object> graph = new ArrayList<>(deep);
        graph.add(game);
        List<Object> connected = Games.getNow().getPipelineObjects();
        List<PlacedWrappers.Wrapper> placed = PlacedWrappers.find(graph);
        for (String mod : mods) {
            List<Replacement> mine = new ArrayList<>();
            List<RemainingReference> retained = new ArrayList<>();

            for (PlacedWrappers.Wrapper one : placed) {
                Object inner = one.mod().equals(mod) ? Lambdas.findWrapped(one.value(), one.field().getType(), mod)
                        : null;
                if (inner != null) {
                    mine.add(new Replacement(one.field(), one.holder(), one.value(), inner));
                }
            }
            Set<String> targets = this.mixinTargets.apply(mod);

            Set<String> uses = this.index.getUsedBy(mod);
            Set<String> owners = new HashSet<>(uses);
            owners.addAll(targets);
            for (String name : owners) {
                Class<?> owner = this.index.find(name);
                if (owner != null && others.test(owner)) {
                    this.fieldGiveBacks.giveBack(owner, null, mod, mine, retained, false);
                }
            }

            this.index.getGroups().forEach(other -> {
                if (!mods.contains(other) && on.test(other) && this.handedTo.apply(other).contains(mod)) {
                    List<Class<?>> set = this.index.getClassesOf(other).stream().filter(this::isInitialized)
                            .filter(others).toList();
                    set.forEach(owner -> this.fieldGiveBacks.giveBack(owner, null, mod, mine, retained, true));
                    LOGGER.info("[Hotwire] the statics of {} classes of {} were looked into for {}'s callbacks",
                            set.size(), other, mod);
                }
            });

            this.fieldGiveBacks.giveBack(game.getClass(), game, mod, mine, retained, true);
            List<Object> holders = new ArrayList<>(near);
            holders.addAll(connected);

            Games.getNow().getCreativeTabs().forEach(holders::add);
            deep.stream().filter(one -> SuperclassNames.containsAny(one.getClass(), targets)
                    || SuperclassNames.containsAny(one.getClass(), uses)).forEach(holders::add);
            Set<Object> done = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Object object : holders) {
                if (others.test(object.getClass()) && done.add(object)) {
                    this.fieldGiveBacks.giveBack(object.getClass(), object, mod, mine, retained, true);
                }
            }
            FieldGiveBacks.checkSameAsGiven(retained, mine);
            planned.put(mod, mine);
        }
        return planned;
    }

    @SuppressWarnings("ReferenceEquality")

    private int putIn(String mod, List<Replacement> planned) {
        List<Replacement> done = new ArrayList<>();
        for (Replacement one : planned) {
            if (ClassKinds.is(one.holder(), Game.REGISTRY)) {
                LOGGER.info("[Hotwire] {} keeps {}'s object: a registry's own data is not given back",
                        one.field().getDeclaringClass().getSimpleName() + "." + one.field().getName(), mod);
                continue;
            }
            try {
                if (one.field().get(one.holder()) == one.modsValue()) {
                    FieldGiveBacks.carry(one.modsValue(), one.put());
                    this.write(one.field(), one.holder(), one.put());
                    done.add(one);
                }
            } catch (IllegalAccessException | RuntimeException e) {
                LOGGER.info("[Hotwire] {} keeps {}'s object: {}", one.field(), mod, e.toString());
            }
        }
        rebuildTabs(done);
        if (!done.isEmpty()) {
            this.replacements.merge(mod, List.copyOf(done), (was, more) -> {
                List<Replacement> all = new ArrayList<>(was);
                all.addAll(more);
                return List.copyOf(all);
            });
            LOGGER.info("[Hotwire] {}'s objects were taken out of {}", mod, done.stream()
                    .map(one -> one.field().getDeclaringClass().getSimpleName() + "." + one.field().getName())
                    .toList());
        }
        return done.size();
    }

}
