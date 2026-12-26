package dev.moon.hotwire.switching;

import com.google.common.collect.Sets;
import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.mixin_copy.ConfigTrim;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.rebuild.TransformerChain;
import dev.moon.hotwire.redefine.AddedOverrides;
import dev.moon.hotwire.redefine.BatchRider;
import dev.moon.hotwire.redefine.BuiltCodecs;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.HeapCensus;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.LambdaNames;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.ReplacedStatics;
import dev.moon.hotwire.redefine.SkippedConstructorCalls;
import dev.moon.hotwire.redefine.StopPoint;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import java.lang.instrument.ClassFileTransformer;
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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

public final class SwitchApplier {
    public interface Game {
        @Nullable Class<?> findLoaded(String internalName);

        byte @Nullable [] findOriginalBytes(String internalName);

        default byte @Nullable [] readOriginalBytes(String internalName) {
            return this.findOriginalBytes(internalName);
        }

        default long getOriginalsVersion() {
            return 0;
        }

        default void forgetOriginalBytes() {
        }

        default byte @Nullable [] findClassFile(String internalName) {
            return this.findOriginalBytes(internalName);
        }

        byte @Nullable [] findConfigBytes(String config);

        default @Nullable Set<String> findLaunchMixinsOf(String config, String target) {
            return null;
        }

        default String findModId(String id) {
            return id;
        }

        default Set<String> findMixinExtensions() {
            return Set.of();
        }

        default @Nullable String findPluginRefmap(String config) {
            return null;
        }

        default Map<String, byte[]> useConfigs(Map<String, byte[]> configs) {
            return Map.of();
        }

        default void restoreConfigs(Set<String> names, Map<String, byte[]> before) {
        }

        default Runnable dropLaunchMixins(Set<String> configs) {
            return () -> { };
        }

        String getSide();

        default boolean isInWorld() {
            return false;
        }

        default boolean isMadeOnce(Class<?> type) {
            return false;
        }

        default boolean isKnownAlive(Class<?> type) {
            return false;
        }

        default @Nullable List<Object> findAllKnown(Class<?> type) {
            return null;
        }

        default boolean isWorldObject(Class<?> type) {
            return false;
        }

        default boolean isSavedWithWorld(Class<?> type) {
            return false;
        }

        default boolean isMadeByReload(Class<?> type) {
            return false;
        }

        default boolean isBakedByReload(Class<?> type) {
            return false;
        }

        default boolean isNeverMadeByReload(Class<?> type) {
            return false;
        }

        default boolean isRegistryEntry(Object value) {
            return false;
        }

        default boolean hasLivePlugin(String config) {
            return false;
        }

        default @Nullable Boolean askPlugin(String config, String target, String mixin) {
            return null;
        }

        default @Nullable Set<String> findPluginAnswers(String config) {
            return null;
        }
    }

    public record ApplyResult(List<String> rebuilt, List<String> notLoaded, List<String> leftBehind,
            List<String> newlyBuilt) {
        public ApplyResult {
            rebuilt = List.copyOf(rebuilt);
            notLoaded = List.copyOf(notLoaded);
            leftBehind = List.copyOf(leftBehind);
            newlyBuilt = List.copyOf(newlyBuilt);
        }

        public ApplyResult(List<String> rebuilt, List<String> notLoaded, List<String> leftBehind) {
            this(rebuilt, notLoaded, leftBehind, List.of());
        }
    }

    record DryRun(ApplyResult applied, ClassRebuilder.@Nullable PreparedRebuild prepared) {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(SwitchApplier.class);

    @SuppressWarnings("UnnecessaryLambda")
    private static final Supplier<Runnable> OWN_HOLD = () -> Games.getNow().hold();

    private final ClassRebuilder rebuilder;
    private final Game game;

    final Map<String, ModMixins> mods;

    private final AtomicInteger changes = new AtomicInteger();
    private final Map<String, String> ownerOfConfig = new ConcurrentHashMap<>();

    private final Set<String> bridged = ConcurrentHashMap.newKeySet();
    private final DuckRebridge.Ride duckRide;

    final Set<String> onAtLaunch = ConcurrentHashMap.newKeySet();

    private final Set<String> started;
    private final MixinChoice choice = new MixinChoice(this::readOriginal, this::getVersionOf);
    private final ShippedClasses shipped = new ShippedClasses(this::readOriginal, this::getOriginalsVersion);
    private final LaunchDecisions decisions;
    private final List<String> unowned;

    private final List<String> launchOrder;

    private volatile OnState on;

    private volatile @Nullable Set<String> onAsSwitchBegan;

    private volatile BiFunction<Set<String>, Set<String>, Set<String>> alsoRebuilt = (switched, on) -> Set.of();

    private volatile BiFunction<Set<String>, Set<String>, Set<String>> loadedLate = (switched, on) -> Set.of();

    private final GuardFlips guardFlips;
    private volatile @Nullable Set<String> patched;

    private record LastDryRun(Set<String> switched, Set<String> onAfter, Set<String> rebuilt) {
    }

    private volatile @Nullable LastDryRun lastDryRun;

    private final Map<String, byte[]> replaced = new ConcurrentHashMap<>();

    private final AtomicLong replacedChanges = new AtomicLong();
    private final Map<String, Long> replacedLast = new ConcurrentHashMap<>();

    private final Set<String> updatedLive = ConcurrentHashMap.newKeySet();

    private final Set<String> adopted = ConcurrentHashMap.newKeySet();

    private volatile Supplier<Runnable> redefinitionHold = OWN_HOLD;

    public void holdRedefinitionWith(Supplier<Runnable> hold) {
        this.redefinitionHold = hold;
    }

    public Supplier<Runnable> getRedefinitionHold() {
        return this.redefinitionHold;
    }

    Runnable holdGame() {
        return this.redefinitionHold.get();
    }

    @SuppressWarnings("ReferenceEquality")
    Runnable holdGameOrRefuse() throws RebuildException {
        if (this.redefinitionHold != OWN_HOLD) {
            return this.holdGame();
        }
        Runnable release = Games.getNow().holdOrRefuse();
        if (release == null) {
            throw new RebuildException(Lang.get("hotwire.switch.game_busy")).asGameBusy();
        }
        return release;
    }

    private final CarriedMixins carriedMixins;
    private volatile BiConsumer<Set<String>, Set<Class<?>>> afterRebuild = (rebuilt, rehashed) -> { };

    private final WaitingCatchUps catchUps = new WaitingCatchUps();

    public void putRightAfterRebuildWith(BiConsumer<Set<String>, Set<Class<?>>> afterRebuild) {
        this.afterRebuild = afterRebuild;
    }

    void rebuildObjectsOf(Set<String> flipped) {
        Games.getNow().getReloads().rebuildObjects(SkippedConstructorCalls.takeUnset(), flipped, Set.of());
    }

    public WaitingCatchUps getCatchUps() {
        return this.catchUps;
    }

    void applyWhilePaused(ClassRebuilder.PreparedRebuild prepared, Runnable beforeChange, Runnable afterChange,
            Runnable whilePaused, Runnable undo, Set<String> flipped, boolean refusable) throws RebuildException {
        if (!prepared.newlyBuilt().isEmpty() || !prepared.pausedReloads().isEmpty()) {
            Games.getNow().getReloads().awaitIdle();
        }
        SwitchTimes.mark("reloads under way");

        LiveObjects.checkWhilePaused(prepared);
        Games.getNow().getReloads().announceRebuild(prepared.newlyBuilt(), prepared.pausedReloads());
        Runnable release = refusable ? this.holdGameOrRefuse() : this.holdGame();
        SwitchTimes.mark("pause game");
        long pausedAt = System.nanoTime();
        try {
            if (this.catchUps.findHolder() == null) {
                Games.getNow().getReloads().closeBuilt(prepared.newlyBuilt());
                SwitchTimes.mark("close objects");
            }
            if (Games.getNow().getReloads().hasHoldFrameAfterStop()) {
                throw new RebuildException("Hotwire's own frame was still being drawn as the classes were to change");
            }
            beforeChange.run();
            Runnable rebuildObjects = RebuildSteps.apply(this.rebuilder, prepared,
                    this.afterRebuild.andThen((rebuilt, rehashed) -> afterChange.run()),
                    Games.getNow()::runOnGameAndWait, this.game.isInWorld(), this.catchUps.findHolder(), flipped);
            try {
                whilePaused.run();
            } catch (RuntimeException | LinkageError e) {
                RebuildSteps.revert(this.rebuilder, prepared, this.afterRebuild);
                throw e;
            }
            SwitchTimes.mark("paused: removals");
            rebuildObjects.run();
            SwitchTimes.mark("rebuild objects");
        } catch (RebuildException | RuntimeException | LinkageError e) {
            undo.run();
            throw e;
        } finally {
            release.run();

            HeapCensus.markChanged();
            LOGGER.info("[Hotwire] the game was paused {} ms", (System.nanoTime() - pausedAt) / 1_000_000);
        }
    }

    public SwitchApplier(ClassRebuilder rebuilder, Game game, Map<String, ModMixins> mods, Set<String> onAtLaunch,
            List<String> unowned) {
        this(rebuilder, game, mods, onAtLaunch, unowned, List.of());
    }

    public SwitchApplier(ClassRebuilder rebuilder, Game game, Map<String, ModMixins> mods, Set<String> onAtLaunch,
            List<String> unowned, List<String> launchOrder) {
        this.rebuilder = rebuilder;
        this.launchOrder = List.copyOf(launchOrder);
        this.game = game;
        this.mods = new ConcurrentSkipListMap<>(mods);
        this.carriedMixins = new CarriedMixins(this.mods, game);
        this.guardFlips = new GuardFlips(this.mods, game, this.onAtLaunch,
                (target, mod) -> rebuilder.isMixedWith(target, mod, this.onAtLaunch.contains(mod)),
                rebuilder::isSetupToRun, rebuilder::hasMissedJoin);
        this.mods.forEach((id, mixins) -> mixins.configs()
                .forEach(config -> this.ownerOfConfig.putIfAbsent(config, id)));
        this.onAtLaunch.addAll(onAtLaunch);
        this.started = Set.copyOf(onAtLaunch);
        this.decisions = new LaunchDecisions(game, this.ownerOfConfig, this.onAtLaunch, this.choice, id -> {
            ModMixins mod = this.mods.get(id);
            return mod == null ? Set.of() : mod.owns();
        }, id -> {
            ModMixins mod = this.mods.get(id);
            return mod == null ? List.of() : mod.configs();
        }, this.mods::keySet);
        this.unowned = List.copyOf(unowned);

        this.on = new OnState(this.getConfigsOf(onAtLaunch), Set.copyOf(this.onAtLaunch), Set.of(), Map.of());
        rebuilder.resolveRunningWith(this::findRunningBytes);
        rebuilder.readClassesWith(this::findOriginal);
        rebuilder.askLoadedWith(name -> game.findLoaded(name.replace('.', '/')) != null);
        rebuilder.findLoadedWith(game::findLoaded);
        this.duckRide = new DuckRebridge.Ride(this.bridged, this.mods, game, rebuilder);
        rebuilder.setRider(this.duckRide);
        rebuilder.getHooks().replayHandlersWhere(type -> !game.isWorldObject(type));
    }

    public void addRider(BatchRider other) {
        this.rebuilder.setRider(BatchRider.combine(other, this.duckRide));
    }

    public void rebuildAlsoWith(BiFunction<Set<String>, Set<String>, Set<String>> also) {
        this.alsoRebuilt = also;
    }

    public void rebuildLateWith(BiFunction<Set<String>, Set<String>, Set<String>> late) {
        this.loadedLate = late;
    }

    public synchronized void learn(String id, ModMixins mixins) {
        this.changes.incrementAndGet();
        this.decisions.forget();
        this.patched = null;
        this.mods.put(id, mixins);
        this.carriedMixins.forget();
        mixins.configs().forEach(config -> this.ownerOfConfig.putIfAbsent(config, id));
    }

    public static Map<String, byte[]> findRefmaps(Map<String, byte[]> configs, Map<String, byte[]> entries) {
        Map<String, byte[]> refmaps = new HashMap<>();
        configs.values().forEach(bytes -> {
            String refmap = ConfigTrim.readRefmapOf(bytes);
            byte[] map = refmap == null ? null : entries.get(refmap);
            if (map != null) {
                refmaps.put(refmap, map);
            }
        });
        return refmaps;
    }

    public synchronized Adoption adoptUpdate(String id, ModMixins mixins, Map<String, byte[]> configs) {
        Set<String> targets = new TreeSet<>(mixins.targets());
        ModMixins old = this.mods.get(id);
        if (old != null) {
            targets.addAll(old.targets());
        }
        boolean atLaunch = this.onAtLaunch.contains(id);
        Map<String, byte[]> before = this.game.useConfigs(configs);

        Set<String> launched = new TreeSet<>(configs.keySet());
        if (old != null) {
            launched.addAll(old.configs());
        }
        Runnable putBack = this.game.dropLaunchMixins(launched);
        this.learn(id, mixins);
        this.onAtLaunch.remove(id);
        this.on = this.makeOnState(this.on.mods());
        return new Adoption(id, old, atLaunch, Set.copyOf(configs.keySet()), before, targets, putBack);
    }

    public record Adoption(String id, @Nullable ModMixins mixins, boolean atLaunch, Set<String> configs,
            Map<String, byte[]> configsBefore, Set<String> targets, Runnable putBack) {
    }

    public synchronized void revertAdoption(Adoption adoption) {
        this.game.restoreConfigs(adoption.configs(), adoption.configsBefore());
        adoption.putBack().run();
        this.forget(adoption.id());
        ModMixins mixins = adoption.mixins();
        if (mixins != null) {
            this.learn(adoption.id(), mixins);
        }
        if (adoption.atLaunch()) {
            this.onAtLaunch.add(adoption.id());
        }
        this.on = this.makeOnState(this.on.mods());
    }

    public synchronized void forget(String id) {
        this.changes.incrementAndGet();
        this.decisions.forget();
        this.patched = null;
        ModMixins mixins = this.mods.remove(id);
        this.carriedMixins.forget();
        if (mixins != null) {
            mixins.configs().forEach(config -> this.ownerOfConfig.remove(config, id));
        }
    }

    boolean isInWorld() {
        return this.game.isInWorld();
    }

    public Game getGame() {
        return this.game;
    }

    public CarriedMixins getCarriedMixins() {
        return this.carriedMixins;
    }

    public ClassRebuilder getRebuilder() {
        return this.rebuilder;
    }

    public ApplyResult apply(Set<String> switched, Set<String> onAfter) throws RebuildException {
        return this.apply(switched, onAfter, () -> { }, () -> { });
    }

    public ApplyResult apply(Set<String> switched, Set<String> onAfter, Runnable beforeHold, Runnable inPause)
            throws RebuildException {
        this.onAsSwitchBegan = this.on.mods();
        try {
            return this.applyNow(switched, onAfter, beforeHold, inPause);
        } finally {
            this.onAsSwitchBegan = null;
            this.changes.incrementAndGet();

            HeapCensus.forget();
        }
    }

    record OnState(List<String> configs, Set<String> mods, Set<String> watched, Map<String, String> late) {
    }

    OnState getOnState() {
        return this.on;
    }

    private OnState makeOnState(Set<String> mods) {
        List<String> configs = this.getConfigsOf(mods);

        List<String> every = this.getConfigsOf(this.mods.keySet());
        Map<String, String> lateFound = ConfigReads.findLateMixins(every,
                this.ownerOfConfig, this.onAtLaunch, this.mods, this.game);
        Set<String> unseen = MixinLists.findAimedAtUnseen(this.mods, this.started);
        if (!unseen.isEmpty()) {
            Map<String, String> all = new HashMap<>(this.decisions.findUnmade(every, unseen,
                    name -> this.findOriginal(name) != null));
            all.putAll(lateFound);
            lateFound = Map.copyOf(all);
        }

        if (!lateFound.isEmpty() || !mods.containsAll(this.onAtLaunch)) {
            TransformerChain.linkBeforeMixin();
        }
        return new OnState(configs, Set.copyOf(mods), Sets.union(this.findDifferingFromLaunch(mods), unseen)
                .immutableCopy(), lateFound);
    }

    DryRun dryRunAsSwitched(List<Set<String>> switches, Set<String> switched, Set<String> onAfter)
            throws RebuildException {
        Set<String> rebuild = new HashSet<>();
        for (Set<String> one : switches) {
            rebuild.addAll(this.findMixedBy(one, onAfter));
        }
        return this.dryRun(switched, onAfter, false, rebuild);
    }

    DryRun dryRunMixing(Set<String> switched, Set<String> onAfter, Set<String> only) throws RebuildException {
        return this.dryRun(switched, onAfter, false, only);
    }

    Set<String> findMixedBy(Set<String> switched, Set<String> onAfter) {
        GuardFlips.Plan plan = HandlerGuards.ENABLED ? this.guardFlips.plan(switched, onAfter,
                this.alsoRebuilt.apply(switched, onAfter), this.replaced.keySet(), false) : null;
        return plan == null ? this.findClassesPatchedBy(switched) : plan.rebuild();
    }

    DryRun dryRun(Set<String> switched, Set<String> onAfter, boolean forClick, @Nullable Set<String> only)
            throws RebuildException {
        for (int round = 0; ; round++) {
            DryRun made = this.tryDryRun(switched, onAfter, forClick, only);
            if (made != null) {
                return made;
            }
            if (round == 16) {
                throw new RebuildException("the classes " + switched + " override offWithSites growing past 16 rounds");
            }
        }
    }

    private @Nullable DryRun tryDryRun(Set<String> switched, Set<String> onAfter, boolean forClick,
            @Nullable Set<String> only) throws RebuildException {
        HeapCensus.forgetOld();
        Map<Class<?>, byte[]> originals = new LinkedHashMap<>();
        List<String> rebuilt = new ArrayList<>();
        List<String> notLoaded = new ArrayList<>();
        Set<String> targets = new LinkedHashSet<>(this.findClassesPatchedBy(switched));
        if (only != null) {
            targets.retainAll(only);
        }
        Set<String> also = new HashSet<>(this.alsoRebuilt.apply(switched, onAfter));
        also.removeAll(targets);
        targets.addAll(also);
        targets.addAll(AddedOverrides.findOwnersOf(targets));
        Set<String> unreadable = ConfigReads.findUnreadable(also, this.game, this.rebuilder);
        SwitchTimes.mark("targets");
        LastDryRun last = forClick ? this.lastDryRun : null;
        Set<String> same = last != null && last.switched().equals(switched) && last.onAfter().equals(onAfter)
                ? last.rebuilt() : null;
        for (String target : targets) {
            Class<?> loaded = this.game.findLoaded(target);
            if (loaded != null && unreadable.contains(target)) {
                LOGGER.info("[Hotwire] {} is left as it is: the JVM cannot give back its bytes", target);
                continue;
            }
            byte[] original = loaded == null ? null : this.findOriginal(target);
            if (loaded == null || original == null || (same != null && !same.contains(target))) {
                notLoaded.add(target);
                continue;
            }
            originals.put(loaded, original);
            rebuilt.add(target);
        }
        if (!ClassRebuilder.isMixOnly()) {
            this.lastDryRun = new LastDryRun(Set.copyOf(switched), Set.copyOf(onAfter), Set.copyOf(rebuilt));
        }
        List<String> configs = this.getConfigsOf(onAfter);
        ClassRebuilder.PreparedRebuild prepared = originals.isEmpty() ? null
                : this.prepare(originals, originals, Map.of(), configs, onAfter, Set.of(), "rebuild");
        if (!targets.containsAll(AddedOverrides.findOwnersOf(targets))) {
            this.lastDryRun = null;
            return null;
        }

        List<String> leftBehind = prepared == null ? List.of()
                : this.carriedMixins.findLeftBehind(prepared.carried(), onAfter).stream()
                        .filter(entry -> !this.isBehindOffSites(entry)).toList();
        if (!leftBehind.isEmpty()) {
            LOGGER.error("[Hotwire] Mods that are off would still patch: {}", leftBehind);
        }
        return new DryRun(new ApplyResult(rebuilt, notLoaded, leftBehind,
                prepared == null ? List.of() : List.copyOf(prepared.newlyBuilt())), prepared);
    }

    public synchronized ApplyResult replace(Collection<String> ids, Map<String, byte[]> incoming, Set<String> on,
            Set<String> targets, Runnable joined) throws RebuildException {
        Map<String, byte[]> classes = LambdaNames.keepAll(incoming, this::readOriginal);
        this.changes.incrementAndGet();

        ReplacedStatics.beginSwitch(Set.of(), on);
        BuiltCodecs.findDue(null);
        TransformerChain.linkBeforeMixin();
        this.decisions.forget();
        Map<String, byte[]> servedBefore = new HashMap<>();
        classes.keySet().forEach(name -> {
            byte[] old = this.replaced.get(name);
            if (old != null) {
                servedBefore.put(name, old);
            }
        });

        Map<String, byte[]> early = new HashMap<>();
        classes.forEach((name, bytes) -> {
            if (!this.replaced.containsKey(name) && this.game.findLoaded(name) == null) {
                early.put(name, bytes);
            }
        });
        this.replaced.putAll(early);
        this.noteReplaced(early.keySet());
        Map<Class<?>, byte[]> originals = new LinkedHashMap<>();
        Map<Class<?>, byte[]> before = new LinkedHashMap<>();
        List<String> rebuilt = new ArrayList<>();
        List<String> notLoaded = new ArrayList<>();

        List<String> unread = new ArrayList<>();
        try {
            for (Map.Entry<String, byte[]> entry : MixinLists.findToRebuild(this.mods, ids, classes, targets,
                    this::findOriginal).entrySet()) {
                Class<?> loaded = this.game.findLoaded(entry.getKey());
                byte[] old = loaded == null ? null : this.findOriginal(entry.getKey());
                if (loaded == null || old == null) {
                    notLoaded.add(entry.getKey());
                    if (loaded != null) {
                        unread.add(entry.getKey());
                    }
                    continue;
                }
                originals.put(loaded, entry.getValue());
                before.put(loaded, old);
                rebuilt.add(entry.getKey());
            }
        } catch (RuntimeException e) {
            this.takeBackEarly(early);
            throw e;
        }
        Runnable served = () -> {
            this.replaced.putAll(classes);
            this.noteReplaced(classes.keySet());
            this.rebuilder.copy().replace(classes);
        };
        if (originals.isEmpty()) {
            served.run();
            joined.run();
            this.updatedLive.addAll(ids);
            return new ApplyResult(rebuilt, notLoaded, List.of());
        }
        ClassRebuilder.PreparedRebuild prepared;
        this.rebuilder.copy().startReplacing(classes);
        try {
            prepared = this.prepare(originals, before, classes, this.on.configs(), on,
                    Set.copyOf(ids), "update");
        } catch (RebuildException | RuntimeException e) {
            this.takeBackEarly(early);
            throw e;
        } finally {
            this.rebuilder.copy().endReplacing();
        }
        Set<String> movedBefore = Linker.getMoved();
        if (!LiveObjects.findHooked(prepared, type -> true).isEmpty()) {
            ReplacedStatics.readAhead();
        }
        try {
            this.applyWhilePaused(prepared, served, () -> { }, joined, () -> { }, Set.of(), true);
        } catch (RebuildException e) {
            classes.keySet().forEach(this.replaced::remove);
            this.replaced.putAll(servedBefore);
            this.noteReplaced(classes.keySet());
            this.rebuilder.copy().restore(classes.keySet(), servedBefore);
            throw e;
        }
        this.updatedLive.addAll(ids);

        try {
            this.rebuildLoadedMeanwhile(notLoaded, on, Set.copyOf(ids));
            DuckRebridge.runAfterSwitch(this.bridged, movedBefore, this.mods, this.game, this.rebuilder);
        } catch (RebuildException | RuntimeException | LinkageError e) {
            List<List<String>> named = sortNamed(e, classes.keySet(), rebuilt, early.keySet(), servedBefore.keySet());
            LOGGER.info("[Hotwire] the classes that failure names: loaded as the update began {}, given its new"
                    + " bytes early {}, an earlier update's {}, none of those {}", named.get(0), named.get(1),
                    named.get(2), named.get(3));

            LOGGER.error("[Hotwire] classes that loaded during the update could not follow it; loaded before it with no"
                    + " bytes from before Mixin: {}", unread, e);
        }
        return new ApplyResult(rebuilt, notLoaded, List.of());
    }

    private void takeBackEarly(Map<String, byte[]> early) {
        early.keySet().removeIf(name -> this.game.findLoaded(name) != null);
        early.keySet().forEach(this.replaced::remove);
        this.noteReplaced(early.keySet());
    }

    private void noteReplaced(Set<String> names) {
        long change = this.replacedChanges.incrementAndGet();
        names.forEach(name -> this.replacedLast.put(name, change));
    }

    public synchronized ApplyResult findShareOf(ApplyResult all, Collection<String> ids, Map<String, byte[]> classes,
            Set<String> targets) {
        Set<String> own = MixinLists.findToRebuild(this.mods, ids, classes, targets, this::findOriginal).keySet();
        return new ApplyResult(all.rebuilt().stream().filter(own::contains).toList(),
                all.notLoaded().stream().filter(own::contains).toList(), List.of());
    }

    public boolean patchesLiveBackend(String id) {
        return this.carriedMixins.patchesLiveBackend(id);
    }

    public Map<String, Set<String>> getPatchersOf(Set<String> classes, Set<String> on, String except) {
        return MixinLists.findPatchersOf(this.mods, classes, on, except);
    }

    byte @Nullable [] findOriginal(String internalName) {
        byte[] replaced = this.replaced.get(internalName);
        byte[] original = replaced != null ? replaced : this.game.findOriginalBytes(internalName);

        if (original != null && original.length == 0) {
            throw new IllegalStateException(internalName + " reads as an empty class file from the game's loader"
                    + " and from its jar");
        }
        return original;
    }

    boolean isServedNew(String internalName) {
        byte[] served = this.replaced.get(internalName);
        return served != null && !Arrays.equals(served, this.game.readOriginalBytes(internalName));
    }

    byte @Nullable [] readOriginal(String internalName) {
        byte[] replaced = this.replaced.get(internalName);
        return replaced != null ? replaced : this.game.readOriginalBytes(internalName);
    }

    long getOriginalsVersion() {
        return this.replacedChanges.get() + this.game.getOriginalsVersion();
    }

    long getVersionOf(String internalName) {
        return this.replacedLast.getOrDefault(internalName, 0L) + this.game.getOriginalsVersion();
    }

    ShippedClasses getShipped() {
        return this.shipped;
    }

    LaunchDecisions getDecisions() {
        return this.decisions;
    }

    @Nullable String findOwnerOfConfig(String config) {
        return this.ownerOfConfig.get(config);
    }

    List<String> findPatching(List<String> configs, Set<String> classes) {
        return MixinLists.findPatching(this.mods, this.ownerOfConfig, configs, classes);
    }

    public ClassFileTransformer makeLoadTimeMixer() {
        return new LoadTimeMixer(this).makeTransformer();
    }

    public boolean isMixedAsItLoads(String internalName) {
        OnState now = this.on;
        return now.watched().contains(internalName) || this.replaced.containsKey(internalName)
                || now.late().containsKey(internalName);
    }

    public boolean isOffSinceLaunch(String mod) {
        return this.onAtLaunch.contains(mod) && !this.isOn(mod);
    }

    boolean isOn(String mod) {
        return this.on.mods().contains(mod);
    }

    LaunchDecisions.Result decideAsLaunched(List<String> configs, String className, Set<String> launch,
            Predicate<String> on) throws RebuildException {
        return this.decisions.of(configs, Map.of(className, launch), on);
    }

    public void adopt(String internalName) {
        this.adopted.add(internalName);
        Linker.useAdopted(this::getAdopted);
    }

    Set<String> getAdopted() {
        return Set.copyOf(this.adopted);
    }

    Set<String> getPatchedNames() {
        Set<String> names = this.patched;
        if (names == null) {
            Set<String> all = new HashSet<>();
            this.mods.values().forEach(mixins -> all.addAll(mixins.targets()));
            names = Set.copyOf(all);
            this.patched = names;
        }
        return names;
    }

    int getChanges() {
        return this.changes.get();
    }

    int countLoaded(Collection<String> classes) {
        int loaded = 0;
        for (String name : classes) {
            if (this.game.findLoaded(name) != null) {
                loaded++;
            }
        }
        return loaded;
    }

    public Set<String> findClassesPatchedBy(Set<String> switched) {
        return MixinLists.findClassesPatchedBy(this.mods, switched);
    }

    List<String> getConfigsOf(Set<String> on) {
        return MixinLists.getConfigsOf(this.mods, on, this.unowned, this.launchOrder);
    }

    private ApplyResult applyNow(Set<String> switched, Set<String> onAfter, Runnable beforeHold,
            Runnable inPause) throws RebuildException {
        ReplacedStatics.beginSwitch(switched, onAfter);
        BuiltCodecs.findDue(null);
        InitHookRuns.beginSwitch(switched, onAfter, id -> {
            ModMixins mixins = this.mods.get(id);
            return mixins == null ? Set.of() : mixins.targets();
        });
        Runnable whilePaused = () -> {
            inPause.run();
            ReplacedStatics.putBackFor(onAfter);
        };
        Set<String> movedBefore = Linker.getMoved();
        OnState before = this.on;
        GuardFlips.Plan plan = HandlerGuards.ENABLED ? this.guardFlips.find(switched, onAfter,
                this.alsoRebuilt.apply(switched, onAfter), this.replaced.keySet()) : null;
        Set<String> loadedMeanwhile = this.rebuilder.watchLoads();
        this.on = this.makeOnState(onAfter);
        GuardFlips.Sites sites = this.guardFlips.new Sites(plan, switched, onAfter);
        if (plan != null && plan.isSitesAlone()) {
            try {
                ReplacedStatics.findKept(Map.of(), Map.of(), onAfter);
                beforeHold.run();
                return this.guardFlips.flip(plan, switched, onAfter, this.holdGameOrRefuse(),
                        whilePaused);
            } catch (RebuildException | RuntimeException | LinkageError e) {
                sites.restore();
                this.on = before;
                this.rebuildForRefused(loadedMeanwhile, before);
                throw e;
            }
        }
        DryRun dryRun;
        this.duckRide.arm(movedBefore);
        try {
            dryRun = this.dryRun(switched, onAfter, true, plan == null ? null : plan.rebuild());
            SwitchTimes.mark("mixins retained");
            ClassRebuilder.PreparedRebuild prepared = dryRun.prepared();
            ReplacedStatics.findKept(prepared == null ? Map.of() : LiveObjects.findHooked(prepared, type -> true),
                    prepared == null ? Map.of() : prepared.mixed(), onAfter);
            BuiltCodecs.findDue(prepared);
            SwitchTimes.mark("statics asked");
            beforeHold.run();

            Runnable beforeChange = Collections.disjoint(switched, onAfter) ? sites::set : () -> { };
            if (prepared != null) {
                this.applyWhilePaused(prepared, beforeChange, sites::set, whilePaused, sites::restore,
                        plan == null ? Set.of() : plan.flipped(), true);
            } else {
                Runnable release = this.holdGameOrRefuse();
                try {
                    sites.setBefore(whilePaused).run();
                } catch (RuntimeException | LinkageError e) {
                    sites.restore();
                    throw e;
                } finally {
                    release.run();
                }

                if (plan != null && !plan.flipped().isEmpty()) {
                    this.rebuildObjectsOf(plan.flipped());
                }
            }
        } catch (RebuildException | RuntimeException | LinkageError e) {
            this.duckRide.disarm();
            sites.restore();
            this.on = before;
            this.rebuildForRefused(loadedMeanwhile, before);
            throw e;
        }
        try {
            this.rebuildLoadedMeanwhile(dryRun.applied().notLoaded(), onAfter, Set.of());

            this.rebuildLoadedMeanwhile(List.copyOf(this.loadedLate.apply(switched, onAfter)), onAfter, Set.of());
        } catch (RebuildException | RuntimeException | LinkageError e) {
            this.duckRide.disarm();
            ClassRebuilder.PreparedRebuild prepared = dryRun.prepared();

            Runnable release = this.holdGame();
            try {
                try {
                    if (!Collections.disjoint(switched, onAfter)) {
                        sites.restore();
                    }
                    if (prepared != null) {
                        RebuildSteps.revert(this.rebuilder, prepared, this.afterRebuild);
                    }
                } finally {
                    sites.restore();
                }
            } finally {
                release.run();
            }
            this.on = before;
            this.rebuildForRefused(loadedMeanwhile, before);
            throw e;
        }
        this.rebuilder.endWatchingLoads();
        SwitchTimes.mark("loaded meanwhile");
        DuckRebridge.runAfterSwitch(this.bridged, this.duckRide.disarm(), this.mods,
                this.game, this.rebuilder);
        SwitchTimes.mark("duck bridges");
        return dryRun.applied();
    }

    private void rebuildForRefused(Set<String> loadedMeanwhile, OnState staying) {
        this.rebuilder.endWatchingLoads();
        List<String> mixedOtherwise = loadedMeanwhile.stream()
                .filter(name -> !staying.mods().equals(this.rebuilder.findLoadedWith(name))).toList();

        if (!mixedOtherwise.isEmpty()) {
            Games.getNow().runUnbudgeted(() -> this.rebuildAsBefore(mixedOtherwise, staying));
        }
    }

    private boolean rebuildAsBefore(List<String> mixedOtherwise, OnState staying) {
        Set<String> movedBefore = Linker.getMoved();
        try {
            this.rebuildLoadedMeanwhile(mixedOtherwise, staying.mods(), Set.of());

            DuckRebridge.runAfterSwitch(this.bridged, movedBefore, this.mods, this.game, this.rebuilder);
            mixedOtherwise.forEach(name -> this.rebuilder.rememberLoadedWith(name, staying.mods()));
            return true;
        } catch (RebuildException | RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] {} loaded while a refused switch ran and keep the mix made for it", mixedOtherwise,
                    e);
            return false;
        }
    }

    static List<List<String>> sortNamed(Throwable thrown, Set<String> classes, Collection<String> loaded,
            Set<String> early, Set<String> before) {
        List<List<String>> sorted = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                new ArrayList<>());
        Throwable at = thrown;
        for (int deep = 0; deep < 16 && at != null; deep++) {
            String said = at instanceof LinkageError ? at.getMessage() : null;
            if (said != null) {
                for (String name : classes) {
                    String binary = name.replace('/', '.');
                    if (said.contains(binary)) {
                        sorted.get(loaded.contains(name) ? 0 : early.contains(name) ? 1
                                : before.contains(name) ? 2 : 3).add(binary);
                    }
                }
            }
            at = at.getCause();
        }
        return sorted;
    }

    private void rebuildLoadedMeanwhile(List<String> notLoaded, Set<String> onAfter, Set<String> replacing)
            throws RebuildException {
        Map<Class<?>, byte[]> originals = new LinkedHashMap<>();
        for (String target : notLoaded) {
            Class<?> loaded = this.game.findLoaded(target);
            byte[] original = loaded == null ? null : this.findOriginal(target);
            if (original != null) {
                originals.put(loaded, original);
            }
        }
        if (originals.isEmpty()) {
            return;
        }
        LOGGER.info("[Hotwire] {} loaded while the switch ran and are rebuilt after it", originals.keySet().stream()
                .map(Class::getName).toList());
        this.applyWhilePaused(this.prepare(originals, originals, Map.of(),
                this.on.configs(), onAfter, replacing,
                "rebuild"), () -> { }, () -> { }, () -> { }, () -> { }, Set.of(), false);
    }

    private Map<String, byte[]> findRunningBytes(Collection<String> internalNames) {
        String loading = LoadTimeMixer.findLoading();
        Map<String, byte[]> found = new HashMap<>();
        List<Class<?>> toRead = new ArrayList<>();
        for (String name : internalNames) {
            Class<?> loaded = this.game.findLoaded(name);

            if (loaded == null || name.startsWith("java/")) {
                continue;
            }
            if (loading != null && loading.startsWith(name + "$")) {
                byte[] known = this.rebuilder.getLoadedBytes().findKnown(loaded);
                if (known != null) {
                    found.put(name, known);
                }
            } else {
                toRead.add(loaded);
            }
        }
        if (!toRead.isEmpty()) {
            List<String> refused = new ArrayList<>();
            try {
                found.putAll(this.rebuilder.getLoadedBytes().makeGameClassReader(toRead, refused));
            } catch (RebuildException e) {
                LOGGER.warn("[Hotwire] the running bytes of {} could not be read, so references to them stay as mixed",
                        internalNames, e);
            }
            if (!refused.isEmpty()) {
                LOGGER.warn("[Hotwire] the running bytes of {} could not be read, so references to them stay as mixed",
                        refused);
            }
        }
        return found;
    }

    private ClassRebuilder.PreparedRebuild prepare(Map<Class<?>, byte[]> originals, Map<Class<?>, byte[]> before,
            Map<String, byte[]> classes, List<String> configs, Set<String> on, Set<String> replacing, String what)
            throws RebuildException {
        StopPoint.check();
        Map<String, byte[]> current = this.rebuilder.getLoadedBytes().readCurrent(originals.keySet());
        SwitchTimes.mark("read back");
        Map<String, Set<String>> carriedNow = new HashMap<>();
        Map<String, Set<String>> atLaunch = new HashMap<>();
        Set<String> rebuilt = new HashSet<>();
        Set<String> comingOn = new HashSet<>(on);
        Set<String> began = this.onAsSwitchBegan;
        comingOn.removeAll(began != null ? began : this.on.mods());
        before.forEach((type, old) -> {
            String name = Type.getInternalName(type);
            byte[] bytes = Objects.requireNonNull(current.get(name));
            rebuilt.add(name);

            Set<String> launched = new HashSet<>(this.rebuilder.launchMixins(type, bytes, old));
            Set<String> applied = this.rebuilder.getAppliedMixins(type, bytes, old);

            launched.removeIf(mixin -> {
                String owner = this.carriedMixins.findModMaking(mixin, id -> true);
                return owner != null && (!on.contains(owner)
                        || (this.updatedLive.contains(owner) && !applied.contains(mixin)));
            });
            atLaunch.put(name, launched);

            Set<String> now = new HashSet<>(applied);
            atLaunch.get(name).stream()
                    .filter(mixin -> this.carriedMixins.findModShipping(mixin.replace('.', '/')) != null
                            || comingOn.contains(this.carriedMixins.findModMaking(mixin, id -> true)))
                    .forEach(now::add);
            carriedNow.put(name, now);
        });

        List<String> saving = this.carriedMixins.findSavingWhileOff(carriedNow, originals, on);
        Set<String> offWithSites = this.carriedMixins.findOwnersAmong(saving, id -> !on.contains(id));

        if (!this.canMixOffWithSites(offWithSites, carriedNow, null)) {
            throw refuseForSaves(what, saving, offWithSites);
        }
        if (!offWithSites.isEmpty()) {
            LOGGER.info("[Hotwire] the {} keeps the mixins of {} behind their sites, as the classes carry them now,"
                    + " for their save hooks", what, offWithSites);
        }
        Set<String> mixedFor = new HashSet<>(on);
        mixedFor.addAll(offWithSites);
        List<String> patching = this.findPatching(offWithSites.isEmpty() ? configs : this.getConfigsOf(mixedFor),
                rebuilt);

        LaunchDecisions.Result decided = this.decisions.of(patching, carriedNow, mixedFor::contains);
        if (ClassRebuilder.isStopAsked()) {
            throw new RebuildException("the rebuild worked out ahead gave way to a switch");
        }
        SwitchTimes.mark("marks and decisions");
        ClassRebuilder.PreparedRebuild mixed = this.rebuilder.prepare(originals, current, classes,
                decided.configs(),
                decided.names(), mixedFor::contains);
        SwitchTimes.mark("mix");

        String refused = InitHookRuns.isAdding() ? MixinCopy.findRefused(this.getConfigsOf(comingOn)) : null;
        if (refused != null) {
            throw new RebuildException("the " + what + " would go in without its patches: " + refused);
        }

        Set<String> staying = new HashSet<>(on);
        staying.removeAll(replacing);
        if (!offWithSites.isEmpty() && !this.canMixOffWithSites(offWithSites, carriedNow, mixed.carried())) {
            throw RebuildException.ofRestartOnly("the " + what + " would give the classes mixins of " + offWithSites
                    + " they do not carry now").withBlamed(offWithSites.stream()
                            .map(id -> RebuildException.MOD_MARK + id).collect(Collectors.toSet()));
        }

        Map<String, Set<String>> changing = new HashMap<>(carriedNow);
        changing.keySet().removeAll(mixed.keptAsIs());
        List<String> lost = this.carriedMixins.findLost(changing, mixed.carried(), mixed.mixed(), staying,
                decided::isAskedAgain, replacing);

        ClassRebuilder.PreparedRebuild prepared;
        try {
            prepared = LiveObjects.check(mixed, current, Games.getNow().getReloads()::isRebuiltWhilePaused, this.game,
                this::findOriginal, this.rebuilder, what, mixin -> {
                    String owner = this.carriedMixins.findModMaking(mixin, id -> true);
                    return owner != null && !mixedFor.contains(owner);
                }, type -> {
                    String shipping = this.carriedMixins.findModShipping(type);
                    return shipping != null && !mixedFor.contains(shipping);
                });
        } finally {
            SwitchTimes.mark("live objects");
        }
        if (!lost.isEmpty() && lost.stream().allMatch(entry -> entry.endsWith(CarriedMixins.SAVES_WHILE_OFF))) {
            throw refuseForSaves(what, lost, this.carriedMixins.findOwnersAmong(lost, id -> !on.contains(id)));
        }
        if (!lost.isEmpty()) {
            this.describeLost(lost, carriedNow, mixed.carried(), decided.configs().keySet(),
                    comingOn.isEmpty() && replacing.isEmpty() ? Level.INFO : Level.WARN);

            Set<String> lacking = new TreeSet<>(this.carriedMixins.findOwnersAmong(lost, id -> true));
            lacking.retainAll(comingOn);
            if (!lacking.isEmpty()) {
                throw RebuildException.ofRestartOnly("the " + what + " would leave out patches " + lacking
                        + " made as the game started: " + lost);
            }
            throw RebuildException.ofLosing("the " + what + " would drop patches of mods that stay on: " + lost,
                            this.carriedMixins.findOwnersOf(lost, on));
        }
        this.rebuilder.checkShapes(prepared);
        SwitchTimes.mark("shape check");
        return prepared;
    }

    private static RebuildException refuseForSaves(String what, List<String> saving, Set<String> waiting) {
        return RebuildException.ofRestartOnly("the " + what + " would lose what these save while off: " + saving)
                .withBlamed(waiting.stream().map(id -> RebuildException.MOD_MARK + id).collect(Collectors.toSet()));
    }

    boolean isBehindOffSites(String entry) {
        int at = entry.indexOf(" <- ");
        String type = entry.substring(0, at);
        String mixin = entry.substring(at + " <- ".length());
        return HandlerGuards.isOff(mixin) && !HandlerGuards.findUnflippableAt(type).contains(mixin)
                && (HandlerGuards.getGuardedMixins(type).contains(mixin)
                        || (this.isInterface(mixin.replace('.', '/')) && !this.isInterface(type)));
    }

    private boolean isInterface(String internalName) {
        byte[] bytes = this.game.findOriginalBytes(internalName);
        return bytes != null && ClassHeader.of(bytes).isInterface();
    }

    private boolean canMixOffWithSites(Set<String> mods, Map<String, Set<String>> carriedNow,
            @Nullable Map<String, Set<String>> after) {
        for (String id : mods) {
            ModMixins mixins = this.mods.get(id);
            if (!this.onAtLaunch.contains(id) || mixins == null) {
                return false;
            }
            for (Map.Entry<String, Set<String>> one : carriedNow.entrySet()) {
                String type = one.getKey();
                if (mixins.rebuildOnly().contains(type) || mixins.fieldsSetUp().contains(type)) {
                    return false;
                }
                Set<String> unflippable = HandlerGuards.findUnflippableAt(type);
                Set<String> check = after == null ? one.getValue() : after.getOrDefault(type, Set.of());
                for (String mixin : check) {
                    if (this.carriedMixins.findModMaking(mixin, id::equals) == null) {
                        continue;
                    }
                    if (!one.getValue().contains(mixin) || unflippable.contains(mixin)
                            || !HandlerGuards.isOff(mixin)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private void describeLost(List<String> lost, Map<String, Set<String>> carriedNow, Map<String, Set<String>> carried,
            Set<String> configs, Level level) {
        Set<String> types = new TreeSet<>();
        lost.forEach(line -> types.add(line.substring(0, line.indexOf(" <- "))));
        for (String type : types) {
            Set<String> missing = new TreeSet<>(carriedNow.getOrDefault(type, Set.of()));
            missing.removeAll(carried.getOrDefault(type, Set.of()));
            Map<String, String> owners = new TreeMap<>();
            missing.forEach(mixin -> owners.put(mixin, String.valueOf(this.carriedMixins.findModMaking(mixin,
                    id -> true))));

            LOGGER.atLevel(level).log("[Hotwire] lost patch detail: {} runs with {} mixins and the new mix carries {};"
                    + " missing {}", type, carriedNow.getOrDefault(type, Set.of()).size(),
                    carried.getOrDefault(type, Set.of()).size(), new Telemetry.Plain(owners.toString()));
        }

        LOGGER.atLevel(level).log("[Hotwire] lost patch detail: the mix read {} configs: {}", configs.size(),
                new Telemetry.Plain(new TreeSet<>(configs).toString()));
    }

    private Set<String> findDifferingFromLaunch(Set<String> on) {
        return MixinLists.findDifferingFromLaunch(this.mods, this.onAtLaunch, on,
                this.guardFlips::isFlipped);
    }

    Set<String> findDroppedAtLaunch(String className, List<String> configs) {
        return this.mods.entrySet().stream().anyMatch(mod -> !this.started.contains(mod.getKey())
                && mod.getValue().owns().contains(className)) ? this.decisions.findAimedAt(className, configs)
                : Set.of();
    }
}
