package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.concurrent.Parallel;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.mixin_copy.AppliedMixins;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.mixin_copy.MixinCopyException;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.StageTimes;
import dev.moon.hotwire.seam.Games;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ClassRebuilder {
    private static final HotwireLoaders SEEING = new HotwireLoaders();
    private static final String HOTWIRE_PACKAGE = "dev/moon/hotwire/";

    private static volatile Predicate<String> wholeClasses = name -> false;

    public static void setWholeClasses(Predicate<String> classes) {
        wholeClasses = classes;
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ClassRebuilder.class);
    private static final Pattern FROM_MOD = Pattern.compile("from mod ([\\w.-]+)");

    private static final Pattern NOT_THERE = Pattern.compile("was not found|was not located in the target class"
            + "|cannot reduce visibility");
    private static final Pattern REFUSED_MIXIN = Pattern.compile("Illegal classload request for ([\\w.$]*[\\w$])");

    private static final Duration SLOW_SPLIT = Duration.ofSeconds(1);

    static final ThreadLocal<BooleanSupplier> STOP = ThreadLocal.withInitial(() -> () -> false);

    final Instrumentation instrumentation;
    private final MixinCopy copy;
    private final LoadedClassBytes loadedBytes;
    private final ClassArrivals arrivals = new ClassArrivals(name -> this.loaded.test(name), this::findClassesOf);

    private final Map<Class<?>, Set<String>> carrying = Collections.synchronizedMap(new WeakHashMap<>());

    private record LastApply(PreparedRebuild prepared, List<Linker.Snapshot> snapshots,
            Map<Class<?>, @Nullable Set<String>> carried, Map<String, byte[]> mixedBefore) {
    }

    private final Map<String, byte[]> mixedNow = new ConcurrentHashMap<>();

    private volatile @Nullable LastApply lastApplied;

    private volatile Set<String> updating = Set.of();

    private final Set<Class<?>> staticsToStart = ConcurrentHashMap.newKeySet();

    private final Set<Class<?>> failedSetups =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private final Map<Class<?>, Set<String>> atLaunch = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<String, Set<String>> launchAtLoad = new ConcurrentHashMap<>();

    private final Map<String, Set<GeneratedNames.Member>> calledAhead = new ConcurrentHashMap<>();

    private final Map<String, Set<String>> loadedWith = new ConcurrentHashMap<>();
    private volatile @Nullable Set<String> loadsWatched;

    private final DefinedClasses launch = new DefinedClasses();

    private final Map<String, Set<String>> reloadedWith = new ConcurrentHashMap<>();

    private final Map<String, Map<String, Long>> droppedAt = new ConcurrentHashMap<>();

    private final DefinedClasses firstDefined = new DefinedClasses();

    private volatile boolean toLaunch;
    private volatile boolean launchChanged;
    private final RebuildCache ahead = new RebuildCache();

    private final CachedMixes mixes;

    public void stopWhen(BooleanSupplier stop) {
        STOP.set(stop);
    }

    public static boolean isStopAsked() {
        return STOP.get().getAsBoolean();
    }

    public void toLaunch(boolean all) {
        this.toLaunch = all && !this.launchChanged;
    }

    public boolean isAsLaunched(String internalName) {
        return this.findMixedNow(internalName) == null && this.loadedWith.get(internalName) == null;
    }

    public byte @Nullable [] findMixedNow(String internalName) {
        return this.mixedNow.get(internalName);
    }

    public Collection<byte[]> getMixedNow() {
        return List.copyOf(this.mixedNow.values());
    }

    public byte @Nullable [] findLaunchBytes(String internalName) {
        return this.launch.find(internalName);
    }

    public void noteReloadedWith(String className, Set<String> fields) {
        this.reloadedWith.merge(className, Set.copyOf(fields), (had, more) -> {
            Set<String> all = new TreeSet<>(had);
            all.addAll(more);
            return Set.copyOf(all);
        });
    }

    public void limitReloadedWith(String className, Set<String> fields, long epoch) {
        this.reloadedWith.computeIfPresent(className, (name, had) -> {
            Set<String> both = new TreeSet<>(had);
            both.retainAll(fields);
            Map<String, Long> dropped = this.droppedAt.computeIfAbsent(name, any -> new ConcurrentHashMap<>());
            for (String field : had) {
                if (!both.contains(field)) {
                    dropped.put(field, epoch);
                }
            }
            return Set.copyOf(both);
        });
    }

    public boolean isReloadedWith(String className, Set<String> fields, long epoch) {
        Set<String> noted = this.reloadedWith.getOrDefault(className, Set.of());
        if (noted.containsAll(fields)) {
            return true;
        }
        Map<String, Long> dropped = this.droppedAt.getOrDefault(className, Map.of());
        Set<String> back = new TreeSet<>();
        for (String field : fields) {
            if (noted.contains(field)) {
                continue;
            }
            Long at = dropped.get(field);
            if (epoch < 0 || at == null || at != epoch) {
                return false;
            }
            back.add(field);
        }
        this.noteReloadedWith(className, back);
        return true;
    }

    public void launchChanged() {
        this.launchChanged = true;
        this.toLaunch = false;
    }

    private static final ThreadLocal<Boolean> MIX_ONLY = ThreadLocal.withInitial(() -> false);

    private final Set<String> constructorsChanged = ConcurrentHashMap.newKeySet();

    public Set<String> takeConstructorsChanged() {
        Set<String> changed = Set.copyOf(this.constructorsChanged);
        this.constructorsChanged.removeAll(changed);
        return changed;
    }

    public static void mixOnly(boolean only) {
        MIX_ONLY.set(only);
    }

    public static boolean isMixOnly() {
        return MIX_ONLY.get();
    }

    private volatile Function<Collection<String>, Map<String, byte[]>> runningOf = names -> Map.of();

    public void resolveRunningWith(Function<Collection<String>, Map<String, byte[]>> runningOf) {
        this.runningOf = runningOf;
    }

    byte @Nullable [] findRunning(String name) {
        return this.runningOf.apply(List.of(name)).get(name);
    }

    private byte @Nullable [] findRunningOrLoading(String name) {
        byte[] running = this.findRunning(name);
        return running != null ? running : this.firstDefined.find(name);
    }

    void learnOverrides(Map<String, byte[]> current, Map<String, byte[]> mixed,
            Function<String, byte @Nullable []> anyClass) {
        AddedOverrides.learn(current, mixed, gaining -> {
            Map<String, byte[]> above = RunningAbove.add(gaining, current, current::get, this.runningOf, anyClass);
            return read -> {
                byte[] running = above.get(read);
                return running != null ? running : anyClass.apply(read);
            };
        });
    }

    private volatile Function<String, byte @Nullable []> bytesOf = name -> null;

    private volatile Predicate<String> loaded = name -> true;

    public void askLoadedWith(Predicate<String> loaded) {
        this.loaded = loaded;
    }

    private volatile Function<String, @Nullable Class<?>> findLoaded = name -> null;

    public void findLoadedWith(Function<String, @Nullable Class<?>> findLoaded) {
        this.findLoaded = findLoaded;
    }

    public @Nullable Class<?> findLoaded(String internalName) {
        return this.findLoaded.apply(internalName);
    }

    public void readClassesWith(Function<String, byte @Nullable []> bytesOf) {
        this.bytesOf = bytesOf;
        StoredArguments.readParentsWith(bytesOf);
    }

    private final Function<String, @Nullable String> argsClassOf;

    private final RebuildHooks hooks = new RebuildHooks();

    private final Relocations relocations = new Relocations();

    private final BatchShapes shapes = new BatchShapes();

    private volatile @Nullable BatchRider rider;

    public void setRider(@Nullable BatchRider rider) {
        this.rider = rider;
    }

    public RebuildHooks getHooks() {
        return this.hooks;
    }

    public Relocations getRelocations() {
        return this.relocations;
    }

    public ClassRebuilder(Instrumentation instrumentation, MixinCopy copy) {
        this(instrumentation, copy, shape -> null);
    }

    public ClassRebuilder(Instrumentation instrumentation, MixinCopy copy,
            Function<String, @Nullable String> argsClassOf) {
        this.argsClassOf = argsClassOf;
        this.instrumentation = instrumentation;
        this.loadedBytes = new LoadedClassBytes(instrumentation);
        this.copy = copy;
        this.mixes = new CachedMixes(copy);
    }

    public CachedMixes getCache() {
        return this.mixes;
    }

    public MixinCopy copy() {
        return this.copy;
    }

    public record PreparedRebuild(Map<Class<?>, ClassSplit.Result> splits, Map<String, Set<String>> carried,
            long mixMillis,
            long splitMillis, Set<String> newlyBuilt, Map<String, Set<String>> replayed, Map<String, byte[]> before,
            @Nullable Supplier<ConstructedFields.Unmade> pausedCheck, Set<String> pausedReloads,
            Map<String, InitHookReplay.Due> hooked, Map<String, byte[]> mixed, Set<String> keptAsIs, boolean setupOnly) {
        public PreparedRebuild {
            splits = Collections.unmodifiableMap(new LinkedHashMap<>(splits));
            carried = Map.copyOf(carried);
            newlyBuilt = Set.copyOf(newlyBuilt);
            replayed = Map.copyOf(replayed);
            before = Map.copyOf(before);
            pausedReloads = Set.copyOf(pausedReloads);
            hooked = Map.copyOf(hooked);
            mixed = Map.copyOf(mixed);
            keptAsIs = Set.copyOf(keptAsIs);
        }

        public PreparedRebuild withPausedCheck(Supplier<ConstructedFields.Unmade> check) {
            return new PreparedRebuild(this.splits, this.carried, this.mixMillis, this.splitMillis, this.newlyBuilt,
                    this.replayed, this.before, check, this.pausedReloads, this.hooked, this.mixed, this.keptAsIs,
                    this.setupOnly);
        }

        public PreparedRebuild withPausedReloads(Set<String> classes) {
            return new PreparedRebuild(this.splits, this.carried, this.mixMillis, this.splitMillis, this.newlyBuilt,
                    this.replayed, this.before, this.pausedCheck, classes, this.hooked, this.mixed, this.keptAsIs,
                    this.setupOnly);
        }
    }

    public void rebuild(Map<Class<?>, byte[]> originals, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> on) throws RebuildException {
        this.apply(this.prepare(originals, this.loadedBytes.readCurrent(originals.keySet()), classes, resources, on,
                mod -> true));
    }

    public PreparedRebuild prepare(Map<Class<?>, byte[]> originals, Map<String, byte[]> current,
            Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> on, Predicate<String> mods) throws RebuildException {
        RebuildCache.Inputs inputs = new RebuildCache.Inputs(originals, current, classes, resources, on, this.toLaunch,
                OffWindowObjects.findMadeWithout(originals.keySet()), this.copy.findClassPathChanges());
        PreparedRebuild cached = this.ahead.find(inputs);
        if (cached != null) {
            LOGGER.info("[Hotwire] the rebuild of {} classes was worked out ahead", originals.size());
            return cached;
        }
        Map<String, Class<?>> byName = new LinkedHashMap<>();
        Map<String, byte[]> readable = new HashMap<>(classes);
        originals.forEach((type, bytes) -> {
            String name = Type.getInternalName(type);
            byName.put(name, type);
            readable.put(name, bytes);
        });
        StageTimes mixing = new StageTimes();
        Map<String, byte[]> mixed = this.mixAll(byName.keySet(), current, readable, resources, on, mods, mixing);
        Function<String, byte @Nullable []> anyClass = read -> {
            byte[] handed = readable.get(read);
            return handed != null ? handed : this.bytesOf.apply(read);
        };
        this.learnOverrides(current, mixed, anyClass);
        mixing.end("overrides");
        Map<String, Set<String>> replayed = new ConcurrentHashMap<>();
        Map<String, InitHookReplay.Due> hooked = new ConcurrentHashMap<>();
        mixed.putAll(this.addCatchUps(byName, originals, current, mixed, mods, replayed, hooked));

        this.refuseGainedAtStart(hooked);
        this.refuseMissingCalls(current, mixed, mods);
        mixing.end("catch-ups");
        if (mixing.getMillis() > SLOW_SPLIT.toMillis()) {
            LOGGER.info("[Hotwire] the mix of {} classes took {}", byName.size(), mixing);
        }
        StopPoint.check();
        StageTimes splitting = new StageTimes();
        Map<String, Set<String>> carried = new HashMap<>();
        mixed.forEach((name, bytes) -> carried.put(name, AppliedMixins.of(bytes, readable.get(name))));
        splitting.end("marks");
        Map<Class<?>, ClassSplit.Result> splits = this.splitAll(byName, originals, current, mixed, anyClass,
                splitting);

        List<String> apart = new ArrayList<>();
        for (Map.Entry<Class<?>, ClassSplit.Result> split : splits.entrySet()) {
            if (!SEEING.seesHotwire(split.getKey().getClassLoader())
                    && (ClassBytes.mentions(split.getValue().target(), HOTWIRE_PACKAGE)
                    || ClassBytes.mentions(split.getValue().sidecar(), HOTWIRE_PACKAGE))) {
                apart.add(split.getKey().getName());
            }
        }
        if (!apart.isEmpty()) {
            throw RebuildException.ofRestartOnly("its mixins are in classes loaded where Hotwire's code cannot be"
                    + " reached: " + apart);
        }
        Set<String> newlyBuilt = this.findNewlyBuilt(splits, originals, current);
        splitting.end("constructors");
        if (splitting.getMillis() > SLOW_SPLIT.toMillis()) {
            LOGGER.info("[Hotwire] the split of {} classes took {}", byName.size(), splitting);
        }

        Set<String> unlinkable = BatchRider.findUnlinkable(splits.keySet());
        if (!unlinkable.isEmpty()) {
            splits.keySet().removeIf(type -> unlinkable.contains(Type.getInternalName(type)));
            mixed.keySet().removeAll(unlinkable);
            carried.keySet().removeAll(unlinkable);
            newlyBuilt.removeAll(unlinkable);
            LOGGER.info("[Hotwire] {} classes that cannot link stay as they are: {}", unlinkable.size(), unlinkable);
        }
        PreparedRebuild prepared = new PreparedRebuild(splits, carried, mixing.getMillis(), splitting.getMillis(),
                newlyBuilt, replayed, current, null, Set.of(), hooked, mixed, unlinkable,
                isSetupOnly(splits, current));
        this.ahead.store(inputs, prepared);
        return prepared;
    }

    private static boolean isSetupOnly(Map<Class<?>, ClassSplit.Result> splits, Map<String, byte[]> current) {
        return splits.entrySet().stream().allMatch(entry -> {
            byte[] running = Objects.requireNonNull(current.get(Type.getInternalName(entry.getKey())));
            byte[] target = entry.getValue().target();
            return Arrays.equals(target, running)
                    || (FieldSlots.isSetUp(entry.getKey()) && SetupOnly.isAlike(running, target,
                    entry.getValue().sidecar()));
        });
    }

    private void refuseMissingCalls(Map<String, byte[]> current, Map<String, byte[]> mixed, Predicate<String> mods)
            throws RebuildException {
        if (!this.updating.isEmpty()) {
            return;
        }
        MissingCalls.MissingUse found = MissingCalls.find(current, mixed, mods,
                name -> this.findLoaded.apply(name) != null,
                name -> {
                    byte[] now = this.findMixedNow(name);
                    if (now != null) {
                        return now;
                    }
                    Class<?> type = this.findLoaded.apply(name);
                    if (type == null) {
                        return null;
                    }

                    byte[] known = this.loadedBytes.findKnown(type);
                    return known != null ? known : LoadedClassBytes.findDefinedEarly(type);
                });
        if (found == null) {
            return;
        }
        Class<?> owner = this.findLoaded.apply(found.owner());
        String mod = null;
        for (String part : found.in().split("\\$", -1)) {
            if (mods.test(part)) {
                mod = part;
                break;
            }
        }
        LOGGER.info("[Hotwire] {} calls {}.{}, which the game has nowhere; refused, as it would throw at a start too",
                mod == null ? found.in() : mod + "'s " + found.in(), found.owner(), found.member());
        if (owner == null || mod == null) {
            throw new RebuildException(found.in() + " calls " + found.owner() + "." + found.member()
                    + ", which the game has nowhere");
        }
        throw new RebuildException(found.in() + " calls " + found.owner() + "." + found.member()
                + ", which the game has nowhere").withNotFitting(Map.of(owner, Set.of(mod)));
    }

    public void startUpdating(Collection<String> ids) {
        this.updating = Set.copyOf(ids);
    }

    public void endUpdating() {
        this.updating = Set.of();
    }

    public boolean isSetupToRun(Class<?> type) {
        return !FieldSlots.isSetUp(type) && !this.failedSetups.contains(type);
    }

    private Set<String> findFailedSetups(List<ClassDefinition> definitions) {
        Set<String> failed = new TreeSet<>();
        for (ClassDefinition definition : definitions) {
            Class<?> type = definition.getDefinitionClass();
            byte[] running = this.loadedBytes.findKnown(type);
            if (running == null || FieldSlots.isSetUp(type)
                    || ClassHeader.of(running).findMethod("<clinit>", "()V") == null) {
                continue;
            }
            try {
                synchronized (REDEFINING) {
                    this.instrumentation.redefineClasses(new ClassDefinition(type,
                            OldClasses.frameForRedefinition(running, type.getClassLoader())));
                }
            } catch (InternalError refused) {
                failed.add(Type.getInternalName(type));
                this.failedSetups.add(type);
                LOGGER.warn("[Hotwire] {}'s own setup failed, and the JVM changes it no more", type.getName());
            } catch (ClassNotFoundException | UnmodifiableClassException | RuntimeException | LinkageError other) {
                LOGGER.debug("[Hotwire] {} was not asked of the JVM: {}", type.getName(), other.toString());
            }
        }
        return failed;
    }

    private Map<String, byte[]> mixAll(Set<String> names, Map<String, byte[]> current, Map<String, byte[]> readable,
            Map<String, byte[]> resources, List<String> on, Predicate<String> mods, StageTimes times)
            throws RebuildException {
        Map<String, byte[]> mixed = new LinkedHashMap<>();
        Set<String> toMix = new LinkedHashSet<>();
        for (String name : names) {
            byte[] launched = this.toLaunch ? this.launch.find(name) : null;
            byte[] running = current.get(name);
            if (launched != null && running != null
                    && this.shapes.findConstructors(launched, null)
                    .equals(this.shapes.findConstructors(running, null))) {
                mixed.put(name, launched);
            } else {
                toMix.add(name);
            }
        }
        times.end("constructors");
        if (!toMix.isEmpty()) {
            Set<String> mixing = new LinkedHashSet<>(toMix);
            Map<String, byte[]> copied = Map.of();
            while (!mixing.isEmpty()) {
                try {
                    copied = this.mixParts(mixing, RunningAbove.add(mixing, readable, this.mixedNow::get,
                            this.runningOf, this.bytesOf), resources, on, mods, STOP.get());
                    break;
                } catch (RebuildException e) {
                    String refused = findRefusedMixin(e);
                    byte[] running = refused == null ? null : current.get(refused);
                    if (running == null || !mixing.remove(refused)) {
                        throw e;
                    }
                    LOGGER.info("[Hotwire] {} is a mixin class Mixin will not load as a class now; it stays as it"
                            + " runs", refused);
                    mixed.put(refused, running);
                }
            }
            copied.forEach(RebuildEvidence::dumpCopy);
            mixed.putAll(copied);
        }
        if (MIX_ONLY.get()) {
            mixed.forEach((name, bytes) -> {
                byte[] running = current.get(name);
                if (running != null && !this.shapes.findConstructors(bytes, null)
                        .equals(this.shapes.findConstructors(running, null))) {
                    this.constructorsChanged.add(name);
                }
            });
            throw RebuildException.ofMixSaved(toMix.size());
        }
        times.end("copy");

        Map<String, byte[]> matched = new ConcurrentHashMap<>();
        Parallel.forEach(mixed.entrySet(), entry -> {
            byte[] running = current.get(entry.getKey());
            if (running != null) {
                matched.put(entry.getKey(), GeneratedNames.matchRunning(running, this.mixedNow.get(entry.getKey()),
                        entry.getValue()));
            }
        });
        mixed.putAll(matched);
        times.end("names");
        return mixed;
    }

    private Map<String, byte[]> addCatchUps(Map<String, Class<?>> byName, Map<Class<?>, byte[]> originals,
            Map<String, byte[]> current, Map<String, byte[]> mixed, Predicate<String> mods,
            Map<String, Set<String>> replayed, Map<String, InitHookReplay.Due> hooked) {
        Map<String, byte[]> retained = new ConcurrentHashMap<>();
        Parallel.forEach(byName.entrySet(), entry -> {
            String name = entry.getKey();
            byte[] bytes = mixed.get(name);
            byte[] running = current.get(name);
            if (bytes == null || running == null) {
                return;
            }
            byte[] original = originals.get(entry.getValue());
            byte[] withInitializers = RetainedInitializers.record(RetainedInitializers.retain(bytes,
                    this.launchOf(name, running), original), this.mixedNow.get(name), original);
            OffWindowReplay.Addition added = OffWindowReplay.add(name, withInitializers, running, original,
                    this.hooks.hasReplayedHandlers(entry.getValue()), this.mixedNow.get(name));
            if (!added.getFields().isEmpty()) {
                replayed.put(name, added.getFields());
            }
            byte[] defined = this.firstDefined.find(name);
            InitHookReplay.Addition caught = InitHookReplay.add(name, added.getBytes(), running,
                    defined != null ? defined : this.launchOf(name, running), this.mixedNow.get(name), original);
            if (caught.findDue() != null) {
                hooked.put(name, caught.findDue());
            }
            byte[] dispatched = AddedOverrides.addDispatch(name, running,
                    ShutOverrides.addDispatch(name, caught.getBytes(), mods));
            retained.put(name, this.relocations.remap(dispatched));
        });
        return retained;
    }

    private Map<Class<?>, ClassSplit.Result> splitAll(Map<String, Class<?>> byName, Map<Class<?>, byte[]> originals,
            Map<String, byte[]> current, Map<String, byte[]> mixed, Function<String, byte @Nullable []> anyClass,
            StageTimes times)
            throws RebuildException {
        Set<String> batchDucks = BatchShapes.findDucksGained(current, mixed, anyClass);
        if (!batchDucks.isEmpty()) {
            LOGGER.info("[Hotwire] the classes rebuilt gain the interfaces {}", batchDucks);
            AccessBridge.openTypes(BatchShapes.findShutTypes(batchDucks, anyClass));
        }
        Set<String> batchMoved = BatchShapes.findMethodsGained(current, mixed);
        batchMoved.addAll(BatchShapes.findDefaultsGained(batchDucks, anyClass));
        Map<String, Set<String>> batchAdded = BatchShapes.findFieldsGained(current, mixed);

        Map<String, Set<String>> elsewhere = new ConcurrentHashMap<>();
        Function<String, Set<String>> addedTo = name -> {
            Set<String> fields = new HashSet<>(batchAdded.getOrDefault(name, Set.of()));
            fields.addAll(FieldHolders.findAddedFields(name));
            return fields;
        };

        Function<String, byte @Nullable []> shaped = name -> {
            byte[] now = mixed.get(name);
            return now != null ? now : anyClass.apply(name);
        };
        Function<String, Set<String>> addedElsewhere = owner -> elsewhere.computeIfAbsent(owner,
                name -> Set.copyOf(FieldHolders.findAddedThrough(name, addedTo, shaped)));
        times.end("shapes");
        Map<String, Object> splitOrFailure = new ConcurrentHashMap<>();
        Parallel.forEach(byName.keySet(), name -> {
            try {
                byte[] against = wholeClasses.test(name) ? mixed.get(name) : current.get(name);
                ClassSplit.Result split = ClassSplit.split(Objects.requireNonNull(against),
                        Objects.requireNonNull(mixed.get(name)), anyClass, read -> {
                            byte[] now = mixed.get(read);
                            now = now != null ? now : this.mixedNow.get(read);
                            now = now != null ? now : this.findRunning(read);
                            return now != null ? now : this.bytesOf.apply(read);
                        }, batchDucks, batchMoved, addedElsewhere);
                byte[] launched = this.launch.find(name);
                split = launched == null ? split : StaleFields.reset(launched,
                        Objects.requireNonNull(mixed.get(name)), split);
                split = launched == null ? split : SwappedFields.guard(originals.get(byName.get(name)), launched,
                        Objects.requireNonNull(mixed.get(name)), split);
                split = WrappedReads.guard(name, split);
                split = StaleFields.markRestarted(this.mixedNow.get(name), Objects.requireNonNull(mixed.get(name)),
                        split);
                splitOrFailure.put(name, split);
                RebuildEvidence.dump(name, Objects.requireNonNull(current.get(name)),
                        Objects.requireNonNull(mixed.get(name)), split);
            } catch (SplitException e) {
                RebuildEvidence.dumpFailed(name, Objects.requireNonNull(current.get(name)),
                        Objects.requireNonNull(mixed.get(name)));
                splitOrFailure.put(name, e);
            }
        });
        times.end("classes");
        Map<Class<?>, ClassSplit.Result> splits = new LinkedHashMap<>();
        for (Map.Entry<String, Class<?>> entry : byName.entrySet()) {
            Object split = splitOrFailure.get(entry.getKey());
            if (split instanceof SplitException e) {
                String message = "could not split " + entry.getKey() + ": " + e.getMessage();
                throw e.isRestartOnly() ? RebuildException.ofRestartOnly(message, e) : new RebuildException(message, e);
            }
            splits.put(entry.getValue(), (ClassSplit.Result) Objects.requireNonNull(split));
        }
        return splits;
    }

    private Set<String> findNewlyBuilt(Map<Class<?>, ClassSplit.Result> splits, Map<Class<?>, byte[]> originals,
            Map<String, byte[]> current) {
        Set<String> newlyBuilt = new TreeSet<>();
        List<String> numbersAlone = new ArrayList<>();
        splits.forEach((type, split) -> {
            String name = Type.getInternalName(type);
            byte[] original = originals.get(type);
            byte[] running = Objects.requireNonNull(current.get(name));
            List<String> was = this.shapes.findConstructors(running, original);
            List<String> now = this.shapes.findConstructors(split.target(), original);
            if (!was.equals(now)) {
                newlyBuilt.add(name);
                LOGGER.debug("[Hotwire] {} builds its objects another way; {}", name,
                        BatchShapes.describeFirstDifference(was, now));
            } else if (!ChangedStatics.findSetupHandlerMods(running)
                    .equals(ChangedStatics.findSetupHandlerMods(split.target()))) {
                newlyBuilt.add(name);
                LOGGER.debug("[Hotwire] {} makes its statics another way, so its objects are built another way", name);
            } else if (!this.shapes.findConstructors(running, original, false)
                    .equals(this.shapes.findConstructors(split.target(), original, false))) {
                numbersAlone.add(name);
            }
        });
        if (!newlyBuilt.isEmpty()) {
            LOGGER.info("[Hotwire] {} classes build their objects another way (each said above): {}",
                    newlyBuilt.size(), List.copyOf(newlyBuilt).subList(0, Math.min(12, newlyBuilt.size())));
        }
        if (!numbersAlone.isEmpty()) {
            LOGGER.info("[Hotwire] {} classes' constructors differ in Mixin's numbers alone, and are built as before:"
                    + " {}", numbersAlone.size(), numbersAlone.subList(0, Math.min(8, numbersAlone.size())));
        }
        return newlyBuilt;
    }

    public static final Object REDEFINING = new Object();

    public void redefine(Map<Class<?>, byte[]> classes) throws RebuildException {
        ClassDefinition[] definitions = new ClassDefinition[classes.size()];
        int at = 0;
        for (Map.Entry<Class<?>, byte[]> entry : classes.entrySet()) {
            definitions[at++] = new ClassDefinition(entry.getKey(), entry.getValue());
        }
        synchronized (REDEFINING) {
            try {
                NextRedefinition.redefine(this.instrumentation, definitions);
            } catch (ClassNotFoundException | UnmodifiableClassException | RuntimeException | LinkageError
                    | InternalError e) {
                throw new RebuildException("could not redefine " + classes.keySet() + ": " + e, e);
            }
            this.loadedBytes.rememberAll(classes);
        }
    }

    public boolean hasStaticsToStart() {
        return !this.staticsToStart.isEmpty();
    }

    public Set<String> startStatics() {
        Set<String> failed = new TreeSet<>();
        for (Class<?> type : this.staticsToStart) {
            int holders = FieldHolders.countHolders(type, false);
            int started = FieldHolders.countHolders(type, true);
            try {
                FieldHolders.startStatics(type);
            } catch (RuntimeException | LinkageError e) {
                failed.add(Type.getInternalName(type));
                LOGGER.info("[Hotwire] {} had {} holders of added fields, {} of them started", type.getName(),
                        holders, started);
                Throwable cause = Causes.findInnermost(e);
                if (cause instanceof IllegalStateException) {
                    LOGGER.info("[Hotwire] The static fields a mod added to {} only set up at a start: {}",
                            type.getName(), cause.toString());
                } else {
                    LOGGER.warn("[Hotwire] The static fields a mod added to {} could not be set up", type.getName(),
                            e);
                }
            }
        }
        this.staticsToStart.clear();
        return failed;
    }

    public void checkShapes(PreparedRebuild prepared) throws RebuildException {
        List<String> changes = RebuildEvidence.findShapeChanges(prepared, prepared.before());
        if (changes.isEmpty()) {
            return;
        }
        Map<String, Class<?>> byName = new LinkedHashMap<>();
        for (Class<?> type : prepared.splits().keySet()) {
            String name = Type.getInternalName(type);
            for (String line : changes) {
                if (line.startsWith(name + ":")) {
                    byName.put(name, type);
                }
            }
        }
        Map<String, byte[]> running = new ConcurrentHashMap<>();
        this.loadedBytes.capture(byName, running, new LinkedHashMap<>());
        List<String> confirmed = RebuildEvidence.findShapeChanges(prepared, running);
        if (!confirmed.isEmpty()) {
            LOGGER.warn("[Hotwire] the rebuild changes the shape of classes the JVM runs, which it refuses: {}",
                    confirmed);

            for (Map.Entry<String, Class<?>> each : byName.entrySet()) {
                Set<String> now = this.carrying.getOrDefault(each.getValue(), Set.of());
                Set<String> next = prepared.carried().getOrDefault(each.getKey(), Set.of());
                Set<String> missing = new TreeSet<>(now);
                missing.removeAll(next);
                Set<String> added = new TreeSet<>(next);
                added.removeAll(now);
                LOGGER.warn("[Hotwire] shape detail: {} runs with {} mixins and the new mix carries {}; missing {},"
                        + " new {}", each.getKey(), now.size(), next.size(), missing, added);
            }
            throw RebuildException.ofRestartOnly("the rebuild would change classes the game runs in a way Java cannot"
                    + " do while it runs: " + confirmed.getFirst() + (confirmed.size() > 1 ? " and "
                    + (confirmed.size() - 1) + " more" : ""));
        }
    }

    private void refuseGainedAtStart(Map<String, InitHookReplay.Due> hooked) throws RebuildException {
        List<String> gained = InitHookReplay.findGainedAtStart(hooked, this.updating);
        if (!gained.isEmpty()) {
            throw RebuildException.ofRestartOnly("the new version hooks moments of the game's start that the old one"
                    + " did not, which only a start runs: " + gained.subList(0, Math.min(6, gained.size())));
        }
    }

    public void apply(PreparedRebuild prepared) throws RebuildException {
        this.refuseGainedAtStart(prepared.hooked());
        this.ahead.clear();
        long start = System.nanoTime();
        List<ClassDefinition> definitions = new ArrayList<>();

        Set<Class<?>> changed = new HashSet<>();
        List<Linker.Snapshot> previous = new ArrayList<>();
        Map<Class<?>, @Nullable Set<String>> carriedBefore = new LinkedHashMap<>();
        Map<Class<?>, byte[]> riding = Map.of();
        long installed;
        long redefined;
        try {
            for (Map.Entry<Class<?>, ClassSplit.Result> entry : prepared.splits().entrySet()) {
                Class<?> type = entry.getKey();
                previous.add(Linker.snapshot(type));
                carriedBefore.put(type, this.carrying.get(type));
                ClassSplit.Result split = entry.getValue();
                Linker.installInBatch(type, split);

                if (Arrays.equals(split.target(), prepared.before().get(Type.getInternalName(type)))) {
                    LOGGER.info("[Hotwire] {} is left as the JVM runs it: its rebuild is the same bytes",
                            type.getName());
                } else {
                    changed.add(type);
                    if (!prepared.setupOnly()) {
                        definitions.add(new ClassDefinition(type, split.target()));
                    }
                }
            }

            AtomicReference<@Nullable Throwable> threw = new AtomicReference<>();
            Games.getNow().runOnGameAndWait(() -> {
                try {
                    FieldHolders.carryOver(prepared.splits().keySet());
                } catch (RuntimeException | LinkageError e) {
                    threw.set(e);
                }
            });
            if (threw.get() instanceof RuntimeException failed) {
                throw failed;
            }
            if (threw.get() instanceof LinkageError failed) {
                throw failed;
            }
            installed = System.nanoTime();
            riding = BatchRider.takeFrom(this.rider, prepared.splits().keySet());

            if (!definitions.isEmpty() || !riding.isEmpty()) {
                BatchRider.redefineWith(this.instrumentation, this.loadedBytes, this.rider, definitions, riding);
            }
            redefined = System.nanoTime();
            Linker.endBatch(prepared.splits().keySet());
        } catch (IllegalAccessException | ClassNotFoundException | UnmodifiableClassException | RuntimeException
                | LinkageError | InternalError e) {
            BatchRider.end(this.rider, riding, false, false);

            previous.forEach(Linker::restore);
            Linker.endBatch(prepared.splits().keySet());
            if (e instanceof UnsupportedOperationException) {
                LOGGER.warn("[Hotwire] The JVM refused the new shape; fields that differ from the JVM's: {}",
                        RebuildEvidence.describeFieldDifferences(prepared, this.loadedBytes, this.instrumentation));
            }
            String why = e.getMessage();
            Set<String> named = Set.of();
            Map<Class<?>, Set<String>> notFitting = Map.of();
            if (e instanceof VerifyError) {
                Map<Class<?>, byte[]> made = new LinkedHashMap<>();
                definitions.forEach(definition -> made.put(definition.getDefinitionClass(),
                        definition.getDefinitionClassFile()));
                List<String> problems = BatchVerifier.findProblems(made);
                LOGGER.warn("[Hotwire] The JVM would not verify the new classes: {}", problems);
                why = problems.isEmpty() ? "a class did not verify" : problems.getFirst();
                named = BatchVerifier.findNamed(made.keySet(), problems);

                Map<Class<?>, byte[]> plain = new LinkedHashMap<>();
                made.keySet().forEach(type -> {
                    byte[] mixedBytes = prepared.mixed().get(Type.getInternalName(type));
                    if (mixedBytes != null) {
                        plain.put(type, mixedBytes);
                    }
                });
                notFitting = BatchVerifier.findNotFitting(plain);
                if (!notFitting.isEmpty()) {
                    LOGGER.warn("[Hotwire] the plain mix fails the same check, at these mods' handlers: {}",
                            notFitting);
                }
            } else if (e instanceof ClassFormatError) {
                Map<Class<?>, byte[]> made = new LinkedHashMap<>();
                definitions.forEach(definition -> made.put(definition.getDefinitionClass(),
                        definition.getDefinitionClassFile()));
                List<String> problems = BatchVerifier.findFormatProblems(made);
                LOGGER.warn("[Hotwire] The JVM found the new classes malformed: {}", problems);
                why = problems.isEmpty() ? "a class was malformed" : problems.getFirst();
                for (String problem : problems) {
                    if (problem.contains("ClassFormatError")) {
                        why = problem;
                        break;
                    }
                }
                named = BatchVerifier.findNamed(made.keySet(), problems);

                for (Class<?> type : made.keySet()) {
                    String internal = Type.getInternalName(type);
                    byte[] mixedBytes = prepared.mixed().get(internal);
                    if (named.contains(internal)) {
                        LOGGER.warn("[Hotwire] malformed {} carries {}; Mixin's own mix of it is {}", internal,
                                prepared.carried().getOrDefault(internal, Set.of()), mixedBytes == null ? "not there"
                                        : BatchVerifier.findJvmProblem(type, mixedBytes) == null ? "well formed"
                                        : "malformed too");
                    }
                }
            } else if (e instanceof NoClassDefFoundError && why != null) {
                notFitting = this.findMissingAtStart(prepared, why);
                if (notFitting.isEmpty()) {
                    LOGGER.info("[Hotwire] no class's own mix fails for want of {}: the split's sidecar did", why);
                }
            }
            if (e instanceof InternalError) {
                named = this.findFailedSetups(definitions);
                why = named.isEmpty() ? why : "the JVM changes no class whose own setup failed: " + named;
            }
            if (notFitting.isEmpty()) {
                LOGGER.warn("[Hotwire] Redefining {} failed and nothing changed", prepared.splits().keySet(), e);
            } else {
                LOGGER.info("[Hotwire] Redefining {} failed and nothing changed: {} does not fit, as at a start",
                        prepared.splits().keySet(), notFitting, e);
            }
            throw new RebuildException("could not redefine " + prepared.splits().keySet() + ": " + why, e)
                    .withBlamed(named).withNotFitting(notFitting);
        }

        Map<String, byte[]> mixedBefore = new HashMap<>(this.mixedNow);
        mixedBefore.keySet().retainAll(prepared.mixed().keySet());
        this.lastApplied = new LastApply(prepared, previous, carriedBefore, mixedBefore);
        prepared.splits().forEach((type, split) -> {
            if (split.fieldHolder() != null && changed.contains(type)) {
                this.staticsToStart.add(type);
            }

            this.loadedBytes.remember(type, split.target());
            if (HandlerGuards.ENABLED) {
                try {
                    HandlerGuards.recordFrom(Type.getInternalName(type), split.target());
                    HandlerGuards.recordSidecar(Type.getInternalName(type), split.sidecar());
                } catch (RuntimeException e) {
                    LOGGER.error("[Hotwire] the handler guards could not read {} as rebuilt", type.getName(), e);
                }
            }
            this.carrying.put(type, prepared.carried().getOrDefault(Type.getInternalName(type), Set.of()));
            RebuildEvidence.checkRunsAsGiven(type, split.target(), this.loaded);
        });
        this.mixedNow.putAll(prepared.mixed());
        changed.forEach(type -> SwitchTables.fill(type, prepared.mixed().get(Type.getInternalName(type))));
        long end = System.nanoTime();
        LOGGER.info("[Hotwire] Rebuilt {} classes ({} already so): mix {} ms, split {} ms, sidecars {} ms, "
                + "redefine {} ms, after {} ms", prepared.splits().size(),
                prepared.splits().size() - definitions.size(), prepared.mixMillis(), prepared.splitMillis(),
                (installed - start) / 1_000_000, (redefined - installed) / 1_000_000, (end - redefined) / 1_000_000);
    }

    public void forgetLastApply() {
        this.lastApplied = null;
    }

    @SuppressWarnings("ReferenceEquality")
    public void revert(PreparedRebuild prepared) throws RebuildException {
        this.staticsToStart.clear();
        LastApply last = this.lastApplied;
        if (last == null || last.prepared() != prepared) {
            throw new RebuildException("only the rebuild just applied can be undone");
        }
        this.lastApplied = null;
        last.snapshots().forEach(Linker::restore);
        Map<Class<?>, byte[]> back = new LinkedHashMap<>();
        prepared.splits().keySet().forEach(type -> back.put(type,
                Objects.requireNonNull(prepared.before().get(Type.getInternalName(type)), type.getName())));
        this.redefine(back);
        back.forEach((type, bytes) -> SwitchTables.fill(type,
                last.mixedBefore().getOrDefault(Type.getInternalName(type), bytes)));
        last.carried().forEach((type, carried) -> {
            if (carried == null) {
                this.carrying.remove(type);
            } else {
                this.carrying.put(type, carried);
            }
        });
        this.mixedNow.keySet().removeAll(prepared.mixed().keySet());
        this.mixedNow.putAll(last.mixedBefore());
        LOGGER.info("[Hotwire] Put {} classes back as they ran before the rebuild", back.size());
    }

    public Set<String> getAppliedMixins(Class<?> type, byte[] current, byte @Nullable [] original) {
        Set<String> known = this.carrying.get(type);
        return known != null ? known : this.launchMixins(type, current, original);
    }

    public Set<String> launchMixins(Class<?> type, byte[] current, byte @Nullable [] original) {
        Set<String> atLoad = this.launchAtLoad.get(Type.getInternalName(type));
        return atLoad != null ? atLoad : this.atLaunch.computeIfAbsent(type, t -> AppliedMixins.of(current, original));
    }

    public void rememberLaunch(String internalName, Set<String> applied) {
        this.launchAtLoad.put(internalName, Set.copyOf(applied));
    }

    public void rememberLoadedWith(String internalName, Set<String> mods) {
        this.loadedWith.put(internalName, Set.copyOf(mods));
        Set<String> watched = this.loadsWatched;
        if (watched != null) {
            watched.add(internalName);
        }
    }

    public Set<String> watchLoads() {
        Set<String> watched = ConcurrentHashMap.newKeySet();
        this.loadsWatched = watched;
        return watched;
    }

    public void endWatchingLoads() {
        this.loadsWatched = null;
    }

    public @Nullable Set<String> findLoadedWith(String internalName) {
        return this.loadedWith.get(internalName);
    }

    public boolean hasMissedJoin(String internalName, Set<String> owns) {
        if (!MissedJoins.isAnyOff(internalName, owns)) {
            return false;
        }
        return Stream.of(MissedJoins.find(internalName, this.findRunning(internalName)),
                MissedJoins.find(internalName, this.mixedNow.get(internalName)))
                .anyMatch(missed -> missed.values().stream()
                        .anyMatch(mixin -> owns.contains(mixin.replace('.', '/'))));
    }

    public boolean isMixedWith(String internalName, String mod, boolean onAtLaunch) {
        Set<String> with = this.loadedWith.get(internalName);
        if (with != null) {
            return with.contains(mod);
        }
        return onAtLaunch && this.findMixedNow(internalName) == null;
    }

    public Class<?>[] getLoadedClasses() {
        return LoadedClassList.of(this.instrumentation);
    }

    public LoadedClassBytes getLoadedBytes() {
        return this.loadedBytes;
    }

    private Class<?>[] findClassesOf(ClassLoader loader) {
        return this.instrumentation.getInitiatedClasses(loader);
    }

    public ClassArrivals getArrivals() {
        return this.arrivals;
    }

    public byte @Nullable [] launchBytes(String internal) {
        return this.launch.find(internal);
    }

    private byte[] launchOf(String internal, byte[] running) {
        if (!this.launch.has(internal)) {
            this.launch.put(internal, running);
            return running;
        }
        byte[] stored = this.launch.find(internal);
        return stored != null ? stored : running;
    }

    static @Nullable String findRefusedMixin(Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            Matcher refused = REFUSED_MIXIN.matcher(String.valueOf(at.getMessage()));
            if (refused.find()) {
                return refused.group(1).replace('.', '/');
            }
        }
        return null;
    }

    public byte[] prepareForLoad(String internal, byte[] copyMix, byte[] launchMix, byte[] original,
            boolean servedNew) {
        byte[] mixed = GeneratedNest.joinNest(copyMix, launchMix);
        if (servedNew) {
            this.launch.put(internal, mixed);
        } else if (!this.launch.has(internal)) {
            this.launch.put(internal, launchMix);
        }
        byte[] prepared = servedNew ? mixed : RetainedInitializers.retain(GeneratedNames.matchRunning(launchMix,
                null, mixed, Objects.requireNonNullElse(this.calledAhead.remove(internal), Set.of())), launchMix,
                original);
        if (!this.firstDefined.has(internal)) {
            this.firstDefined.put(internal, prepared);
        }
        OffWindowObjects.markRecording(internal, OffWindowReplay.isRecording(prepared));
        return prepared;
    }

    public byte[] mixForLoad(String internal, byte[] original, Map<String, byte[]> resources, List<String> configs,
            Predicate<String> mods) throws RebuildException {
        byte[] mixed = this.mixParts(Set.of(internal), Map.of(internal, original), resources, configs, mods,
                () -> false)
                .get(internal);
        GeneratedNames.findCalled(internal, Objects.requireNonNull(mixed, internal)).forEach((owner, members) -> {
            if (this.findRunning(owner) == null) {
                this.calledAhead.computeIfAbsent(owner, key -> ConcurrentHashMap.newKeySet()).addAll(members);
            }
        });
        return mixed;
    }

    private Map<String, byte[]> mixParts(Set<String> targets, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, Predicate<String> mods, BooleanSupplier stop)
            throws RebuildException {
        try {
            List<MixinCopy.MixResult> parts = this.mixes.mix(targets, classes, resources, configs, stop);
            if (stop.getAsBoolean()) {
                throw new RebuildException("the rebuild worked out ahead gave way to a switch");
            }

            Map<String, byte[]> mixed = new LinkedHashMap<>();
            for (MixinCopy.MixResult part : parts) {
                Map<String, String> argsNames = new HashMap<>();
                part.argsShapes().forEach((name, shape) -> {
                    String running = this.argsClassOf.apply(shape);
                    if (running != null) {
                        argsNames.put(name, running);
                    }
                });
                if (!part.generated().isEmpty()) {
                    this.hooks.onGenerated(GeneratedNest.open(part.generated(), name -> {
                        byte[] running = this.findRunning(name);
                        return running != null ? running : part.classes().get(name);
                    }));
                }
                SyntheticArgs.rename(part.classes(), argsNames)
                        .forEach((name, bytes) -> mixed.put(name,
                                GeneratedNames.matchReferences(bytes, this::findRunningOrLoading,
                                        Linker::getMovedOf)));
            }
            targets.forEach(target -> mixed.computeIfPresent(target,
                    (name, bytes) -> this.hooks.applyAfterMixin(name, bytes, mods)));
            return mixed;
        } catch (MixinCopyException e) {
            String message = String.valueOf(e.getMessage());
            throw isNewerExtrasAsked(e) ? RebuildException.ofRestartOnly(message, e) : new RebuildException(message, e);
        }
    }

    public static boolean isOlderExtrasRefusing(@Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof ClassCastException) {
                for (StackTraceElement frame : at.getStackTrace()) {
                    if (frame.getClassName().endsWith(".FactoryRedirectWrapperMixinTransformer")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Map<Class<?>, Set<String>> findMissingAtStart(PreparedRebuild prepared, String missing) {
        Map<Class<?>, Set<String>> found = new LinkedHashMap<>();
        for (Class<?> type : prepared.splits().keySet()) {
            String internal = Type.getInternalName(type);
            byte[] plain = prepared.mixed().get(internal);
            byte[] now = prepared.before().get(internal);
            if (plain == null || now == null || !BatchVerifier.isMissingAtLink(type, plain, missing)) {
                continue;
            }
            Set<String> had = this.getAppliedMixins(type, now, null);
            Set<String> mods = new TreeSet<>();
            for (String mixin : prepared.carried().getOrDefault(internal, Set.of())) {
                String mod = had.contains(mixin) ? null : Linker.findMixinOwner(mixin.replace('.', '/'));
                if (mod != null) {
                    mods.add(mod);
                }
            }
            if (!mods.isEmpty()) {
                found.put(type, mods);
            }
        }
        return found;
    }

    public static @Nullable String findOwnMixinMisfit(@Nullable Throwable thrown, Set<String> comingOn) {
        boolean misfit = false;
        String mod = null;
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            String type = at.getClass().getSimpleName();
            misfit |= type.equals("InjectionError") || type.equals("InvalidInjectionException")
                    || type.equals("InvalidAccessorException") || (type.equals("InvalidMixinException")
                    && NOT_THERE.matcher(String.valueOf(at.getMessage())).find());
            Matcher named = FROM_MOD.matcher(String.valueOf(at.getMessage()));
            while (named.find()) {
                if (comingOn.contains(named.group(1))) {
                    mod = named.group(1);
                }
            }
        }
        return misfit ? mod : null;
    }

    static boolean isNewerExtrasAsked(Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            for (StackTraceElement frame : at.getStackTrace()) {
                if (frame.getClassName().endsWith(".mixinextras.config.MixinExtrasConfig")
                        && frame.getMethodName().equals("determineMinVersion")) {
                    return true;
                }
            }
        }
        return false;
    }
}
