package dev.moon.hotwire.switching;

import dev.moon.hotwire.engine.CloseGuard;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.plan.SwitchPlan;
import dev.moon.hotwire.plan.SwitchPlanner;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.RegistrationJournal;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModSwitcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModSwitcher.class);

    public sealed interface Result {
        SwitchPlan plan();

        record Done(SwitchPlan plan, SwitchApplier.ApplyResult applied, long millis) implements Result {
        }

        record Refused(SwitchPlan plan) implements Result {
        }

        record Failed(SwitchPlan plan, RebuildException cause) implements Result {
        }
    }

    private volatile ModGraph graph;

    private final Map<String, Set<String>> goingAlong = new ConcurrentHashMap<>();
    private volatile SwitchPlanner planner;
    final SwitchApplier applier;
    private final Progress progress;
    private final RegistrationJournal registrations;
    private final Set<String> off = ConcurrentHashMap.newKeySet();

    private volatile Set<String> leaving = Set.of();
    private volatile List<String> stayedOn = List.of();
    private final Map<String, String> restartOnly = new ConcurrentHashMap<>();

    private final Set<String> ranOnAfterOff = ConcurrentHashMap.newKeySet();

    private static final int NAMED_ROUNDS = 4;
    private final BiConsumer<String, @Nullable String> restartLearned;

    private static final Pattern MIX_REFUSED = Pattern.compile("Mixin could not patch ([\\w.$]+):");

    private static final Pattern NO_TARGET = Pattern.compile("could not find any targets matching");
    private static final Pattern HOOK_WORD = Pattern.compile("[$]([A-Za-z0-9_-]+)(?=[$])");

    private final Map<String, String> offBecauseOf = new HashMap<>();
    private volatile List<String> leftOut = List.of();

    private final Object rebuilding = new Object();

    private final Set<Set<String>> reopenedFamilies = ConcurrentHashMap.newKeySet();

    private final Set<Set<String>> worldBound = ConcurrentHashMap.newKeySet();

    private final Set<Set<String>> overBudget = ConcurrentHashMap.newKeySet();

    private volatile @Nullable SwitchPlan waiting;

    private final AtomicInteger busy = new AtomicInteger();

    private final AtomicReference<@Nullable SwitchPlan> nextAhead = new AtomicReference<>();

    private volatile @Nullable Thread aheadWorker;

    private final SwitchCacheFiller filler;
    private volatile Runnable afterStopListeners = () -> { };

    private volatile Consumer<List<String>> readAhead = order -> { };

    private volatile Consumer<List<String>> searchBeforeHold = order -> { };
    @SuppressWarnings("ThreadPriorityCheck")
    private final ExecutorService aheadThread = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("hotwire-ahead").daemon().priority(Thread.MIN_PRIORITY).factory());

    public interface Lifecycle {
        Lifecycle NONE = new Lifecycle() {
            @Override
            public void onStopping(String id) {
            }

            @Override
            public void onStarted(String id) {
            }
        };

        void onStopping(String id);

        default void onServerStopping(String id) {
        }

        void onStarted(String id);

        default void onStayed(String id) {
            this.onStarted(id);
        }

        default void prepareSwitch(SwitchPlan plan) {
        }

        default CompletableFuture<?> whenStopped() {
            return CompletableFuture.completedFuture(null);
        }

        default void tellBackOn(List<String> order) {
        }

        default void finishSwitch(SwitchPlan plan, boolean done, Predicate<String> isOn) {
        }
    }

    public record Checks(Predicate<String> reopenToTurnOn, Function<Set<String>, Set<String>> calledByWorld,
            Function<Set<String>, Set<String>> inRegistries, Map<String, String> restartKnown,
            BiConsumer<String, @Nullable String> restartLearned) {
        public static final Checks NONE = new Checks(id -> false, mods -> Set.of(), mods -> Set.of(), Map.of(),
                (id, why) -> { });
    }

    private final Lifecycle lifecycle;
    private final Predicate<String> reopenToTurnOn;
    private final Function<Set<String>, Set<String>> calledByWorld;
    private final Function<Set<String>, Set<String>> inRegistries;

    public ModSwitcher(ModGraph graph, SwitchPlanner planner, SwitchApplier applier, Progress progress,
            RegistrationJournal registrations) {
        this(graph, planner, applier, progress, registrations, Lifecycle.NONE);
    }

    public ModSwitcher(ModGraph graph, SwitchPlanner planner, SwitchApplier applier, Progress progress,
            RegistrationJournal registrations, Lifecycle lifecycle) {
        this(graph, planner, applier, progress, registrations, lifecycle, Checks.NONE);
    }

    public ModSwitcher(ModGraph graph, SwitchPlanner planner, SwitchApplier applier, Progress progress,
            RegistrationJournal registrations, Lifecycle lifecycle, Checks checks) {
        this.reopenToTurnOn = checks.reopenToTurnOn();
        this.calledByWorld = checks.calledByWorld();
        this.inRegistries = checks.inRegistries();
        this.restartOnly.putAll(checks.restartKnown());
        this.restartLearned = checks.restartLearned();
        this.graph = graph;
        this.planner = planner;
        this.applier = applier;
        this.progress = progress;
        SwitchTimes.tellParts(progress::showAfter);
        this.registrations = registrations;
        this.lifecycle = lifecycle;
        this.filler = new SwitchCacheFiller(new FillHost(), applier);
    }

    public SwitchCacheFiller getFiller() {
        return this.filler;
    }

    final class FillHost implements SwitchCacheFiller.Host {
        @Override
        public Object getLock() {
            return ModSwitcher.this.rebuilding;
        }

        @Override
        public boolean isSwitching() {
            return ModSwitcher.this.waiting != null || ModSwitcher.this.busy.get() > 0
                    || ModSwitcher.this.nextAhead.get() != null || ModSwitcher.this.aheadWorker != null;
        }

        @Override
        public List<String> getIds() {
            return List.copyOf(ModSwitcher.this.graph.getIds());
        }

        @Override
        public boolean isOn(String id) {
            return ModSwitcher.this.isOn(id);
        }

        @Override
        public Set<String> findOnNow() {
            Set<String> on = new LinkedHashSet<>(ModSwitcher.this.graph.getIds());
            on.removeAll(ModSwitcher.this.off);
            return on;
        }

        @Override
        public SwitchPlan planOff(String id) {
            return ModSwitcher.this.planner.planOff(List.of(id), ModSwitcher.this.getOff());
        }

        @Override
        public @Nullable RebuildException tryOff(SwitchPlan plan) {
            return ModSwitcher.this.dryRun(plan) instanceof Result.Failed failed ? failed.cause() : null;
        }

        @Override
        public @Nullable RebuildException tryOffAll(Set<String> mods, List<String> parts) {
            SwitchPlan plan = ModSwitcher.this.planner.planOff(mods, ModSwitcher.this.getOff());
            if (plan.isRefused()) {
                return null;
            }
            List<Set<String>> offs = new ArrayList<>();
            for (String id : parts) {
                offs.add(Set.copyOf(ModSwitcher.this.planner.planOff(List.of(id), ModSwitcher.this.getOff()).order()));
            }
            return ModSwitcher.this.dryRun(plan, offs) instanceof Result.Failed failed ? failed.cause() : null;
        }
    }

    public void noteFamilyReopened(Collection<String> family) {
        this.reopenedFamilies.add(Set.copyOf(family));
    }

    public void forgetWorld() {
        this.worldBound.retainAll(this.overBudget);
        this.reopenedFamilies.retainAll(this.overBudget);
    }

    void noteWorldBuilt(List<String> order, boolean budget) {
        if (order.size() == 1) {
            this.worldBound.add(Set.copyOf(order));
        } else {
            this.noteFamilyReopened(order);
        }
        if (budget) {
            this.overBudget.add(Set.copyOf(order));
        }
    }

    public boolean needsReopen(SwitchPlan plan) {
        return !plan.isRefused() && this.isWorldBound(plan);
    }

    private boolean isWorldBound(SwitchPlan plan) {
        return this.applier.isInWorld() && (touchesWorldBound(this.worldBound, plan.order())
                || (plan.order().size() > 1 && this.reopenedFamilies.contains(Set.copyOf(plan.order())))
                || (plan.direction() == SwitchPlan.Direction.ON && this.isOnForReopen(plan.order())));
    }

    public boolean isOnForReopen(Collection<String> family) {
        return this.applier.isInWorld() && ((family.size() > 1 && this.reopenedFamilies.contains(Set.copyOf(family)))
                || family.stream().anyMatch(this.reopenToTurnOn));
    }

    public synchronized void replan(SwitchPlanner planner) {
        this.planner = planner;
    }

    public Set<String> findUses(String mod) {
        return this.graph.getUses(mod);
    }

    public synchronized Runnable learn(ModGraph graph, SwitchPlanner planner, Collection<String> addedIds) {
        ModGraph graphBefore = this.graph;
        SwitchPlanner plannerBefore = this.planner;
        Set<String> ids = Set.copyOf(addedIds);
        this.applier.getRebuilder().launchChanged();
        this.graph = graph;
        this.planner = planner;
        this.off.addAll(ids);
        return () -> {
            synchronized (this) {
                this.graph = graphBefore;
                this.planner = plannerBefore;
                this.off.removeAll(ids);
            }
        };
    }

    public boolean isOn(String id) {
        return !this.off.contains(this.graph.resolve(id));
    }

    public boolean isLeaving(String id) {
        return this.leaving.contains(this.graph.resolve(id));
    }

    public Set<String> getOff() {
        return Set.copyOf(this.off);
    }

    public Result turnOff(Collection<String> asked) {
        return this.turnOff(asked, order -> { });
    }

    public Result turnOff(Collection<String> asked, Consumer<List<String>> out) {
        this.stayedOn = List.of();
        List<String> rest = new ArrayList<>(this.findGoing(asked));
        Set<String> staying = new LinkedHashSet<>(asked);
        staying.removeAll(rest);

        List<String> ranOn = rest.stream().filter(id -> this.ranOnAfterOff.contains(this.graph.resolve(id))).toList();
        if (!ranOn.isEmpty() && ranOn.size() == rest.size()) {
            String why = this.restartOnly.getOrDefault(this.graph.resolve(ranOn.getFirst()), "its code ran on");
            return new Result.Failed(this.planner.planOff(rest, this.getOff()), RebuildException.ofRestartOnly(why));
        }
        rest.removeAll(ranOn);
        staying.addAll(ranOn);
        tellStaying(staying, asked);
        Result result = this.turnOffWhole(rest, out);

        for (int round = 0; round < NAMED_ROUNDS && rest.size() > 1 && isOfSomeAsked(result)
                && !this.hasMoreAlong(rest, result); round++) {
            if (result instanceof Result.Failed failed && failed.cause().reopenFixes()
                    && !failed.cause().isRestartOnly()) {
                return result;
            }

            Map<String, Result> alone = new LinkedHashMap<>();
            Set<String> named = this.findNamed(rest, result);
            if (named.isEmpty()) {
                named = this.findRefusers(rest, true, alone);
            } else if (result instanceof Result.Failed failed) {
                Set<String> blamed = failed.cause().findBlamedMods();
                if (!blamed.isEmpty() && named.stream().map(this.graph::resolve).toList().containsAll(blamed)) {
                    named.stream().filter(id -> blamed.contains(this.graph.resolve(id)))
                            .forEach(id -> alone.put(id, failed));
                }
            }
            alone.forEach((id, own) -> this.remember(List.of(id), own));
            staying.addAll(named);
            rest.removeAll(named);
            if (rest.isEmpty()) {
                return result;
            }
            tellStaying(staying, asked);
            result = this.turnOffWhole(rest, out);
        }
        if (rest.size() == 1) {
            this.remember(rest, result);
        }
        if (result instanceof Result.Done) {
            this.stayedOn = List.copyOf(staying);

            rest.forEach(id -> {
                if (this.restartOnly.remove(this.graph.resolve(id)) != null) {
                    this.restartLearned.accept(this.graph.resolve(id), null);
                }
            });
        }
        return result;
    }

    private static void tellStaying(Set<String> staying, Collection<String> asked) {
        if (!staying.isEmpty()) {
            LOGGER.info("[Hotwire] {} of the {} asked off stay on, they do not go off while the game runs: {}",
                    staying.size(), asked.size(), staying);
        }
    }

    public void learnRestartOnly(String id, String why) {
        String known = this.graph.resolve(id);
        this.restartOnly.put(known, why);
        this.ranOnAfterOff.add(known);
        this.restartLearned.accept(known, why);
    }

    private void remember(Collection<String> mods, Result result) {
        if (result instanceof Result.Failed failed && failed.cause().isRestartOnly()) {
            mods.forEach(id -> {
                String known = this.graph.resolve(id);
                if (isBlamingOthers(failed.cause(), known)) {
                    return;
                }
                String why = String.valueOf(failed.cause().getMessage());
                this.restartOnly.put(known, why);
                this.restartLearned.accept(known, why);
            });
        }
    }

    private static boolean isBlamingOthers(RebuildException cause, String mod) {
        return cause.findBlamedMods().stream().anyMatch(blamed -> !blamed.equals(mod));
    }

    public Map<String, String> getRestartOnly() {
        return Collections.unmodifiableMap(this.restartOnly);
    }

    private Set<String> findNamed(List<String> mods, Result result) {
        if (!(result instanceof Result.Failed failed)) {
            return Set.of();
        }
        Set<String> blamed = new HashSet<>(failed.cause().getBlamedClasses());
        failed.cause().getParts().forEach(part -> blamed.addAll(part.getBlamedClasses()));
        Set<String> words = new HashSet<>();
        blamed.add(String.valueOf(failed.cause().getMessage()));
        blamed.forEach(text -> HOOK_WORD.matcher(text).results().forEach(word -> words.add(word.group(1))));
        Set<String> named = new LinkedHashSet<>();
        for (String id : mods) {
            String known = this.graph.resolve(id);
            if (blamed.contains(RebuildException.MOD_MARK + known) || words.contains(known)
                    || words.contains(known.replace('-', '_'))) {
                named.add(id);
            }
        }
        if (named.isEmpty()) {
            Set<String> patchers = this.graph.findPatchersOf(blamed);
            mods.stream().filter(id -> patchers.contains(this.graph.resolve(id))).forEach(named::add);
        }
        return named;
    }

    public List<String> getStayedOn() {
        return this.stayedOn;
    }

    private static boolean isAnswered(Result result) {
        return result instanceof Result.Refused || (result instanceof Result.Failed failed
                && (failed.cause().isRestartOnly() || failed.cause().reopenFixes()));
    }

    static boolean isOfSomeAsked(Result result) {
        return isAnswered(result)
                || (result instanceof Result.Failed failed && !failed.cause().getLosing().isEmpty());
    }

    private Set<String> findRefusers(List<String> mods, boolean refused, Map<String, Result> alone) {
        Result own = refused ? null : this.dryRun(mods, true);
        if (own != null && !isOfSomeAsked(own)) {
            return Set.of();
        }
        if (mods.size() == 1) {
            if (own != null) {
                alone.put(mods.getFirst(), own);
            }
            return Set.of(mods.getFirst());
        }
        int half = mods.size() / 2;
        Set<String> found = new LinkedHashSet<>(this.findRefusers(mods.subList(0, half), false, alone));
        found.addAll(this.findRefusers(mods.subList(half, mods.size()), false, alone));
        return found.isEmpty() ? new LinkedHashSet<>(mods) : found;
    }

    public void setAfterStopListeners(Runnable wait) {
        this.afterStopListeners = wait;
    }

    private Result turnOffWhole(Collection<String> asked, Consumer<List<String>> out) {
        Result result = this.run(this.planOffWhole(asked), out);
        if (result instanceof Result.Failed failed && !failed.cause().getLosing().isEmpty()) {
            Set<String> losing = failed.cause().getLosing();
            Set<String> along = this.withGoingAlong(asked, id -> true);
            along.addAll(losing);
            if (!this.planner.planOff(along, this.getOff()).isRefused()) {
                asked.forEach(id -> this.goingAlong.computeIfAbsent(id, key -> ConcurrentHashMap.newKeySet())
                        .addAll(losing));
                LOGGER.info("[Hotwire] the off of {} would leave {} without their patches; they go with it", asked,
                        losing);
            } else {
                LOGGER.warn("[Hotwire] Switching off {} failed and nothing changed", asked, failed.cause());
            }
        }
        return result;
    }

    public boolean hasMoreAlong(Collection<String> asked, Result result) {
        return result instanceof Result.Failed failed && !failed.cause().getLosing().isEmpty()
                && this.planOff(asked).order().containsAll(failed.cause().getLosing());
    }

    private List<String> findGoing(Collection<String> asked) {
        List<String> planned = List.copyOf(asked);
        if (planned.size() > 1 && this.planOffWhole(planned).isRefused()) {
            planned = planned.stream().filter(id -> !this.planOffWhole(List.of(id)).isRefused()).toList();
        }
        List<String> going = planned.stream().filter(id -> !this.restartOnly.containsKey(this.graph.resolve(id)))
                .toList();
        return !going.isEmpty() ? going : !planned.isEmpty() ? planned : List.copyOf(asked);
    }

    private Set<String> withGoingAlong(Collection<String> asked, Predicate<String> test) {
        Set<String> out = new LinkedHashSet<>(asked);
        asked.forEach(id -> this.goingAlong.getOrDefault(id, Set.of()).stream().filter(test).forEach(out::add));
        return out;
    }

    public Result turnOn(Collection<String> asked) {
        return this.turnOn(asked, order -> { });
    }

    public Result turnOn(Collection<String> asked, Consumer<List<String>> back) {
        Set<String> deleted = new LinkedHashSet<>();
        SwitchPlan plan = ServerRules.check(this.planner.planOn(this.withComingBack(asked, deleted), this.getOff()));
        this.leftOut = List.copyOf(deleted);
        return this.run(plan, back);
    }

    public Set<String> findPatchedBy(Collection<String> ids) {
        return this.applier.findClassesPatchedBy(Set.copyOf(ids));
    }

    public Set<String> findChangedBy(Collection<String> ids) {
        Set<String> changed = new TreeSet<>();
        for (String id : ids) {
            Set<String> patched = new HashSet<>(this.applier.findClassesPatchedBy(Set.of(id)));
            patched.removeAll(this.graph.getAddsOnly(id));
            changed.addAll(patched);
        }
        return changed;
    }

    public SwitchPlan planOff(Collection<String> asked) {
        return this.planOffWhole(this.findGoing(asked));
    }

    public SwitchPlan planOffWhole(Collection<String> asked) {
        return this.planner.planOff(this.withGoingAlong(asked, id -> true), this.getOff());
    }

    public SwitchPlan planOn(Collection<String> asked) {
        return ServerRules.check(this.planner.planOn(this.withComingBack(asked, new LinkedHashSet<>()),
                this.getOff()));
    }

    public List<String> getLeftOut() {
        return this.leftOut;
    }

    public List<SwitchPlan.Refusal.Breaks> findConflicts(Collection<String> asked) {
        return this.planner.findConflicts(this.withComingBack(asked, new LinkedHashSet<>()), this.getOff());
    }

    public SwitchPlan planOnAfter(Collection<String> asked, Collection<String> goingOff) {
        Set<String> after = new HashSet<>(this.getOff());
        after.addAll(goingOff);

        return ServerRules.check(this.planner.planOn(this.withComingBack(asked, new LinkedHashSet<>()), after));
    }

    private Set<String> withComingBack(Collection<String> asked, Set<String> deleted) {
        return this.withOffTogether(this.withGoingAlong(asked, id -> this.off.contains(id)
                && !this.isDeletedAlong(id, deleted)), deleted);
    }

    private boolean isDeletedAlong(String id, Set<String> deleted) {
        if (this.planner.isGone(id) || this.graph.find(id).isEmpty()) {
            deleted.add(id);
            return true;
        }
        return false;
    }

    private synchronized Set<String> withOffTogether(Collection<String> asked, Set<String> deleted) {
        Set<String> ids = new LinkedHashSet<>();
        asked.forEach(id -> ids.add(this.graph.resolve(id)));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Map.Entry<String, String> removed : this.offBecauseOf.entrySet()) {
                String id = removed.getKey();
                if (ids.contains(removed.getValue()) && this.off.contains(id) && !deleted.contains(id)
                        && !this.isDeletedAlong(id, deleted)) {
                    grew |= ids.add(id);
                }
            }
        }
        return ids;
    }

    private synchronized void remember(SwitchPlan plan, boolean goingOff) {
        for (String id : plan.order()) {
            SwitchPlan.Reason why = plan.why().get(id);
            String cause = switch (why) {
                case SwitchPlan.Reason.DependsOn on -> on.mod();
                case SwitchPlan.Reason.NestedIn nested -> nested.container();
                case SwitchPlan.Reason.Ships ships -> ships.nested();
                case SwitchPlan.Reason.Asked picked -> goingOff ? this.findCarriedCopy(id, plan) : null;
                case null, default -> null;
            };
            if (goingOff && cause != null) {
                this.offBecauseOf.put(id, cause);
            } else {
                this.offBecauseOf.remove(id);
            }
        }
    }

    private @Nullable String findCarriedCopy(String container, SwitchPlan plan) {
        for (String other : plan.order()) {
            if (!other.equals(container) && plan.why().get(other) instanceof SwitchPlan.Reason.Asked
                    && this.graph.getContainers(other).contains(container)) {
                return other;
            }
        }
        return null;
    }

    public Result dryRun(Collection<String> asked, boolean off) {
        SwitchPlan plan = off ? this.planner.planOff(asked, this.getOff())
                : ServerRules.check(this.planner.planOn(asked, this.getOff()));
        return plan.isRefused() ? new Result.Refused(plan) : this.dryRun(plan);
    }

    public @Nullable RebuildException tryTogether(Set<String> goingOff, Set<String> comingOn) {
        Set<String> switched = new HashSet<>(goingOff);
        switched.addAll(comingOn);
        Set<String> onAfter = new LinkedHashSet<>(this.graph.getIds());
        onAfter.removeAll(this.off);
        onAfter.removeAll(goingOff);
        onAfter.addAll(comingOn);
        synchronized (this.rebuilding) {
            try {
                this.applier.dryRunAsSwitched(List.of(switched), switched, onAfter);
                return null;
            } catch (RebuildException e) {
                return e;
            }
        }
    }

    private Result dryRun(SwitchPlan plan) {
        return this.dryRun(plan, List.of(Set.copyOf(plan.order())));
    }

    private Result dryRun(SwitchPlan plan, List<Set<String>> switches) {
        boolean off = plan.direction() == SwitchPlan.Direction.OFF;
        Set<String> onAfter = this.onAfter(plan, off);
        long start = System.nanoTime();
        try {
            this.applier.getRebuilder().toLaunch(!off && onAfter.containsAll(this.graph.getIds()));
            SwitchApplier.DryRun dryRun = this.applier.dryRunAsSwitched(switches, Set.copyOf(plan.order()),
                    onAfter);
            return new Result.Done(plan, dryRun.applied(), (System.nanoTime() - start) / 1_000_000);
        } catch (RebuildException e) {
            return new Result.Failed(plan, e);
        } finally {
            this.applier.getRebuilder().toLaunch(false);
        }
    }

    public void prepareAhead(Collection<String> asked, boolean off) {
        SwitchPlan plan = off ? this.planOff(asked) : this.planOn(asked);
        if (!plan.isRefused() && !plan.order().isEmpty() && this.nextAhead.getAndSet(plan) == null) {
            this.aheadThread.execute(this::workAhead);
        }
    }

    public Progress getProgress() {
        return this.progress;
    }

    public void searchBeforeHoldWith(Consumer<List<String>> search) {
        this.searchBeforeHold = search;
    }

    public void readAheadWith(Consumer<List<String>> read) {
        this.readAhead = read;
    }

    private void runRegistrations(Consumer<List<String>> theirs, List<String> order, boolean goingOff) {
        if (!goingOff) {
            this.withGamePaused(() -> this.tickEach(order, this.registrations::restore));
            SwitchTimes.mark("registrations back");
        }
        try {
            theirs.accept(order);
        } catch (HoldBudgetException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] what {} {} could not all be {}", order, goingOff ? "left in others" : "left behind",
                    goingOff ? "taken out" : "put back", e);
        }
        for (int i = 0; i < order.size(); i++) {
            this.progress.tick(i);
        }

        if (!goingOff) {
            SwitchTimes.mark("reload");
            this.lifecycle.tellBackOn(order);
            this.tickEach(order, this.lifecycle::onStarted);
            SwitchTimes.mark("start listeners");
        }
    }

    public boolean isBusy() {
        return this.busy.get() > 0;
    }

    public void setBusy(boolean busy) {
        if (busy) {
            this.busy.incrementAndGet();

            this.filler.runFaster();
        } else {
            this.busy.decrementAndGet();
        }
    }

    @SuppressWarnings("ThreadPriorityCheck")
    private void workAhead() {
        Thread.currentThread().setPriority(Thread.MIN_PRIORITY);

        this.aheadWorker = Thread.currentThread();
        SwitchPlan plan;
        try {
            plan = this.workNextAhead();
        } finally {
            this.aheadWorker = null;
        }

        if (plan != null && plan.direction() == SwitchPlan.Direction.OFF && this.waiting == null
                && this.busy.get() == 0 && this.nextAhead.get() == null) {
            this.readAhead.accept(plan.order());
        }
    }

    private @Nullable SwitchPlan workNextAhead() {
        SwitchPlan plan = this.nextAhead.getAndSet(null);
        if (plan == null || this.waiting != null || this.busy.get() > 0) {
            return null;
        }
        synchronized (this.rebuilding) {
            if (this.busy.get() > 0) {
                return null;
            }
            this.applier.getRebuilder().stopWhen(() -> {
                SwitchPlan click = this.waiting;
                SwitchPlan newer = click != null ? click : this.nextAhead.get();
                return newer != null && !isSameSwitch(newer, plan);
            });

            LiveObjects.setAhead(true);
            try {
                Result ahead = this.dryRun(plan);
                if (ahead instanceof Result.Failed failed) {
                    LOGGER.debug("[Hotwire] {} was not worked out ahead: {}", plan.order(), failed.cause().toString());

                    List<String> order = plan.order();
                    this.remember(order.size() == 1 ? order : this.findNamed(order, ahead), ahead);
                }
            } finally {
                LiveObjects.setAhead(false);
                this.applier.getRebuilder().stopWhen(() -> false);
            }
        }
        return plan;
    }

    private volatile boolean runnerEnds;

    public void showBegun(SwitchPlan plan, String doing) {
        this.runnerEnds = true;
        this.progress.begin(plan.direction() == SwitchPlan.Direction.OFF, this.makeQueue(plan));
        this.progress.count(doing, 0, 0);
    }

    public List<Progress.Entry> previewOff(Collection<String> asked) {
        SwitchPlan plan = this.planOff(asked);
        return plan.isRefused() ? List.of() : this.makeQueue(plan);
    }

    private List<Progress.Entry> makeQueue(SwitchPlan plan) {
        List<Progress.Entry> queue = new ArrayList<>();

        boolean anyListed = plan.order().stream().anyMatch(PlayerMessages::isListed);
        for (String id : plan.order()) {
            if (anyListed && !PlayerMessages.isListed(id)) {
                continue;
            }
            SwitchPlan.Reason why = plan.why().get(id);
            queue.add(new Progress.Entry(this.nameOf(id), why == null ? "" : switch (why) {
                case SwitchPlan.Reason.Asked asked -> Lang.get("hotwire.progress.why.asked");
                case SwitchPlan.Reason.DependsOn depends -> Lang.get("hotwire.progress.why.depends",
                        this.nameOf(depends.mod()));
                case SwitchPlan.Reason.NestedIn nested -> Lang.get("hotwire.progress.why.nested",
                        this.nameOf(nested.container()));
                case SwitchPlan.Reason.Ships ships -> Lang.get("hotwire.progress.why.ships",
                        this.nameOf(ships.nested()));
                case SwitchPlan.Reason.NeededBy needed -> Lang.get("hotwire.progress.why.needed_by",
                        this.nameOf(needed.mod()));
            }, id));
        }
        return queue;
    }

    private RebuildException tellNotFitting(RebuildException e) {
        Map<Class<?>, Set<String>> notFitting = e.getNotFitting();
        if (notFitting.isEmpty()) {
            return e;
        }
        Map.Entry<Class<?>, Set<String>> first = notFitting.entrySet().iterator().next();
        String owner = Owners.findModOf(first.getKey());
        String patchers = first.getValue().stream().map(this::nameOf).collect(Collectors.joining(", "));
        String said = Lang.get("hotwire.switch.not_fitting", patchers,
                owner == null ? first.getKey().getSimpleName() : this.nameOf(owner));
        return new RebuildException(said, e).withBlamed(e.getBlamedClasses()).withNotFitting(notFitting);
    }

    private List<String> findClashing(RebuildException e, SwitchPlan plan) {
        return leaveOutStarted(this.findPatchingBeside(e, plan), plan.order(), this.applier.onAtLaunch);
    }

    static List<String> leaveOutStarted(List<String> others, Collection<String> switched, Set<String> onAtLaunch) {
        return onAtLaunch.containsAll(switched) ? others.stream().filter(id -> !onAtLaunch.contains(id)).toList()
                : others;
    }

    private List<String> findPatchingBeside(RebuildException e, SwitchPlan plan) {
        for (Throwable at = e; at != null; at = at.getCause()) {
            String taker = MixinCopy.findRedirectedBy(String.valueOf(at.getMessage()));
            if (taker != null && !plan.order().contains(taker) && this.isOn(taker) && ModPolicy.isSwitchable(taker)) {
                return List.of(taker);
            }
        }
        for (Throwable at = e; at != null; at = at.getCause()) {
            Matcher refused = MIX_REFUSED.matcher(String.valueOf(at.getMessage()));
            if (refused.find()) {
                String target = refused.group(1).replace('.', '/');
                List<String> others = this.graph.findPatchersOf(Set.of(target)).stream()
                        .filter(id -> !plan.order().contains(id) && this.isOn(id) && ModPolicy.isSwitchable(id))
                        .toList();
                if (others.isEmpty()) {
                    String asked = plan.order().getLast();
                    List<String> own = this.graph.findPatchersOf(Set.of(target)).stream()
                            .filter(plan.order()::contains).toList();
                    others = own.size() < 2 ? List.of() : own.stream().filter(id -> !id.equals(asked)).toList();
                }
                return others;
            }
        }
        return List.of();
    }

    private RebuildException tellClash(RebuildException e, SwitchPlan plan) {
        if (!e.getNotFitting().isEmpty()) {
            return e;
        }

        for (Throwable at = e; at != null; at = at.getCause()) {
            Matcher absent = NO_TARGET.matcher(String.valueOf(at.getMessage()));
            if (absent.find()) {
                return new RebuildException(Lang.get("hotwire.switch.no_target"), e)
                        .withBlamed(e.getBlamedClasses());
            }
        }
        List<String> others = this.findClashing(e, plan);
        if (!others.isEmpty()) {
            String said = Lang.get("hotwire.switch.clash",
                    others.stream().map(this::nameOf).collect(Collectors.joining(", ")));
            return new RebuildException(said, e).withBlamed(e.getBlamedClasses());
        }
        return e;
    }

    private String nameOf(String id) {
        return this.graph.find(id).map(ModManifest::name).orElse(id);
    }

    public void hideProgress() {
        this.runnerEnds = false;
        if (this.progress.isBusy()) {
            this.progress.end();
        }
    }

    private Set<String> onAfter(SwitchPlan plan, boolean goingOff) {
        Set<String> offAfter = new HashSet<>(this.off);
        if (goingOff) {
            offAfter.addAll(plan.order());
        } else {
            plan.order().forEach(offAfter::remove);
        }
        Set<String> onAfter = new LinkedHashSet<>(this.graph.getIds());
        onAfter.removeAll(offAfter);
        return onAfter;
    }

    static boolean isSameSwitch(SwitchPlan one, SwitchPlan other) {
        return one.direction() == other.direction() && one.order().equals(other.order());
    }

    private Result run(SwitchPlan asked, Consumer<List<String>> theirs) {
        SwitchPlan plan = ServerRules.check(asked);

        if (!plan.isRefused() && plan.order().isEmpty()) {
            return new Result.Done(plan, new SwitchApplier.ApplyResult(List.of(), List.of(), List.of()), 0);
        }
        if (!plan.isRefused()) {
            this.lifecycle.prepareSwitch(plan);
        }
        boolean done = false;
        try {
            Result result = this.runTold(plan, theirs);
            done = result instanceof Result.Done;
            if (!done) {
                Telemetry.did(plan.direction() == SwitchPlan.Direction.OFF ? "off" : "on", plan.order(),
                        result.getClass().getSimpleName(), 0);
            }
            return result;
        } finally {
            this.lifecycle.finishSwitch(plan, done, this::isOn);
        }
    }

    @SuppressWarnings("ThreadPriorityCheck")
    private Result runTold(SwitchPlan plan, Consumer<List<String>> theirs) {
        if (this.isWorldBound(plan)) {
            return this.runAlone(plan, theirs, true);
        }
        this.waiting = plan;
        Thread worker = this.aheadWorker;
        if (worker != null) {
            worker.setPriority(Thread.NORM_PRIORITY);
        }
        this.filler.runFaster();
        try {
            synchronized (this.rebuilding) {
                this.waiting = null;
                SwitchTimes.mark("work ahead");
                return this.runAlone(plan, theirs, false);
            }
        } finally {
            this.waiting = null;

            this.applier.getRebuilder().forgetLastApply();
        }
    }

    private static boolean isOverBudget(Throwable thrown) {
        return Causes.hasCause(thrown, HoldBudgetException.class);
    }

    private void stopServers(SwitchPlan plan, AtomicReference<@Nullable Runnable> ahead,
            AtomicReference<@Nullable RebuildException> refused, Supplier<Runnable> ownHold,
            AtomicReference<CompletableFuture<?>> stops) {
        try {
            ahead.set(this.applier.holdGameOrRefuse());
        } catch (RebuildException e) {
            refused.set(e);
            throw new IllegalStateException(e);
        }
        this.applier.holdRedefinitionWith(() -> {
            Runnable begun = ahead.getAndSet(null);
            return begun != null ? begun : ownHold.get();
        });
        plan.order().forEach(this.lifecycle::onServerStopping);
        stops.set(this.lifecycle.whenStopped());
        awaitStops(stops.get(), plan.order());
        SwitchTimes.mark("server stop listeners");
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void endStoppingOnceStopped(CompletableFuture<?> stops, List<String> order) {
        CompletableFuture.allOf(stops, this.lifecycle.whenStopped())
                .completeOnTimeout(null, STOP_MOST_SECONDS * 2, TimeUnit.SECONDS)
                .whenComplete((done, thrown) -> Tripwire.endStopping(order));
    }

    private static final long STOP_MOST_SECONDS = 120;

    private static void awaitStops(CompletableFuture<?> stops, List<String> order) {
        try {
            stops.get(STOP_MOST_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.debug("[Hotwire] a stop listener of {} threw: {}", order, String.valueOf(e.getCause()));
        } catch (TimeoutException e) {
            LOGGER.warn("[Hotwire] the stop listeners of {} still ran after {} s; the switch goes on beside them",
                    order, STOP_MOST_SECONDS);
        }
    }

    private Result runAlone(SwitchPlan plan, Consumer<List<String>> theirs, boolean isWorldBound) {
        if (plan.isRefused()) {
            return new Result.Refused(plan);
        }
        boolean goingOff = plan.direction() == SwitchPlan.Direction.OFF;
        this.leaving = goingOff ? Set.copyOf(plan.order()) : Set.of();
        long start = System.nanoTime();
        if (!this.progress.isBusy()) {
            this.progress.begin(goingOff, this.makeQueue(plan));
        }
        try {
            this.progress.step(1, plan.order().isEmpty() ? "" : this.nameOf(plan.order().getFirst()));
            Set<String> onAfter = this.onAfter(plan, goingOff);
            if (isWorldBound || this.isWorldBound(plan)) {
                throw RebuildException.ofWorldBuilt(plan.order() + " changed how this world's objects are built when"
                        + " it last switched: they are the world's, so it changes with the world saved and opened"
                        + " again");
            }
            this.checkReopenFirst(plan, onAfter);

            AtomicBoolean stopped = new AtomicBoolean();

            AtomicReference<@Nullable Runnable> ahead = new AtomicReference<>();
            AtomicReference<@Nullable RebuildException> refused = new AtomicReference<>();

            AtomicReference<CompletableFuture<?>> stops =
                    new AtomicReference<>(CompletableFuture.completedFuture(null));
            Supplier<Runnable> ownHold = this.applier.getRedefinitionHold();
            Runnable beforeHold = !goingOff ? () -> { } : () -> {
                this.searchBeforeHold.accept(plan.order());
                SwitchTimes.mark("elements found");
                stopped.set(true);
                Tripwire.beginStopping(plan.order());
                try {
                    this.tickEach(plan.order(), this.lifecycle::onStopping);
                    SwitchTimes.mark("stop listeners");
                    this.afterStopListeners.run();
                    SwitchTimes.mark("stop listeners' reloads");
                    this.stopServers(plan, ahead, refused, ownHold, stops);
                } finally {
                    this.endStoppingOnceStopped(stops.get(), plan.order());
                }
                this.tickEach(plan.order(), this.registrations::remove);
                SwitchTimes.mark("registrations out");
            };
            SwitchApplier.ApplyResult applied;
            AtomicBoolean ran = new AtomicBoolean();
            try {
                this.applier.getRebuilder().toLaunch(!goingOff && onAfter.containsAll(this.graph.getIds()));

                Runnable whilePaused = () -> {
                    if (ran.compareAndSet(false, true)) {
                        this.runRegistrations(theirs, plan.order(), goingOff);
                    }
                };
                applied = this.applier.apply(Set.copyOf(plan.order()), onAfter, beforeHold, whilePaused);
                whilePaused.run();
            } catch (RebuildException | RuntimeException | LinkageError e) {
                RebuildException failure = refused.get() != null ? refused.get()
                        : e instanceof RebuildException known ? known
                        : isOverBudget(e) ? new RebuildException(plan.order() + " took longer than the hold's"
                        + " budget to take out of what others hold; it stays as it was, and changes with the world"
                        + " saved and opened again", e, true)
                        : new RebuildException("the switch threw: " + e, e);
                if (failure.isWorldBuilt()) {
                    this.noteWorldBuilt(plan.order(), isOverBudget(e));
                }
                if (stopped.get()) {
                    this.withGamePaused(() -> plan.order().forEach(this.registrations::restore));
                    plan.order().forEach(this.lifecycle::onStayed);
                } else if (!goingOff && ran.get()) {
                    plan.order().forEach(this.lifecycle::onStopping);
                    plan.order().forEach(this.lifecycle::onServerStopping);
                    this.withGamePaused(() -> plan.order().forEach(this.registrations::remove));
                }
                throw failure;
            } finally {
                this.applier.getRebuilder().toLaunch(false);
                if (goingOff) {
                    this.applier.holdRedefinitionWith(ownHold);

                    Runnable left = ahead.getAndSet(null);
                    if (left != null) {
                        left.run();
                    }
                }
            }
            Set<String> offAfter = new HashSet<>(this.graph.getIds());
            offAfter.removeAll(onAfter);

            this.off.addAll(offAfter);
            this.off.retainAll(offAfter);
            this.leaving = Set.of();
            this.remember(plan, goingOff);

            if (goingOff && plan.order().stream().anyMatch(id -> !this.registrations.getLive(id).isEmpty())) {
                this.withGamePaused(() -> this.tickEach(plan.order(), this.registrations::remove));
            }
            plan.order().forEach(id -> this.progress.advance());
            return new Result.Done(plan, applied, (System.nanoTime() - start) / 1_000_000);
        } catch (RebuildException e) {
            this.progress.markUndone();

            if (e.reopenFixes()) {
                this.noteWorldBuilt(plan.order(), false);
            }
            if (e.reopenFixes() || e.isRestartOnly()) {
                LOGGER.info("[Hotwire] Switching {} {} needs {}, and nothing changed: {}",
                        goingOff ? "off" : "on", plan.order(),
                        e.reopenFixes() ? "the world saved and opened again" : "a restart", e.getMessage());
            } else if (!goingOff && !this.applier.onAtLaunch.containsAll(plan.order())
                    && ClassRebuilder.findOwnMixinMisfit(e, Set.copyOf(plan.order())) != null) {
                LOGGER.info("[Hotwire] Switching on {} failed and nothing changed: {}'s own patch does not fit this"
                        + " game, as it would not at a start ({})", plan.order(),
                        ClassRebuilder.findOwnMixinMisfit(e, Set.copyOf(plan.order())), e.getMessage());
            } else if (!goingOff && !e.getNotFitting().isEmpty()) {
                LOGGER.info("[Hotwire] Switching on {} failed and nothing changed: a patch does not fit this game,"
                        + " as it would not at a start ({})", plan.order(), e.getMessage());
            } else if (ClassRebuilder.isOlderExtrasRefusing(e)) {
                LOGGER.info("[Hotwire] Switching {} {} failed and nothing changed: a mod there needs a newer Fabric"
                        + " Loader than this game runs, whose MixinExtras cannot read its mixins ({})",
                        goingOff ? "off" : "on", plan.order(), e.getMessage());
            } else if (!goingOff && e.getNotFitting().isEmpty() && !this.findClashing(e, plan).isEmpty()) {
                LOGGER.info("[Hotwire] Switching on {} failed and nothing changed: it clashes with {}, as it would at"
                        + " a start ({})", plan.order(), this.findClashing(e, plan), e.getMessage());
            } else if (goingOff && !e.getLosing().isEmpty()) {
                LOGGER.info("[Hotwire] Switching off {} would strip {}, and nothing changed: {}", plan.order(),
                        e.getLosing(), e.getMessage());
            } else if (CloseGuard.isBegun()) {
                LOGGER.info("[Hotwire] Switching {} {} failed and nothing changed: the game was closing ({})",
                        goingOff ? "off" : "on", plan.order(), e.getMessage());
            } else {
                LOGGER.warn("[Hotwire] Switching {} {} failed and nothing changed", goingOff ? "off" : "on",
                        plan.order(), e);
            }
            return new Result.Failed(plan, goingOff ? this.tellNotFitting(e)
                    : this.tellClash(this.tellNotFitting(e), plan));
        } finally {
            if (!this.runnerEnds) {
                this.progress.end();
            }
        }
    }

    private void tickEach(List<String> order, Consumer<String> work) {
        for (int i = 0; i < order.size(); i++) {
            work.accept(order.get(i));
            this.progress.tick(i);
        }
    }

    private void withGamePaused(Runnable change) {
        Runnable release = this.applier.holdGame();
        try {
            change.run();
        } finally {
            release.run();
        }
    }

    static boolean touchesWorldBound(Set<Set<String>> worldBound, List<String> order) {
        for (Set<String> bound : worldBound) {
            if (!Collections.disjoint(bound, order)) {
                return true;
            }
        }
        return false;
    }

    private void checkReopenFirst(SwitchPlan plan, Set<String> onAfter) throws RebuildException {
        Set<String> switched = Set.copyOf(plan.order());
        try {
            LiveObjects.reopenFirst(switched, onAfter, this.reopenToTurnOn, this.applier.getGame());
            LiveObjects.reopenFirstOff(switched, onAfter, this.calledByWorld, this.applier.getGame());
            Set<String> going = new HashSet<>(switched);
            going.removeAll(onAfter);
            Set<String> holding = going.isEmpty() ? Set.of() : this.inRegistries.apply(going);
            if (!holding.isEmpty()) {
                throw RebuildException.ofRestartOnly(holding + " keep objects of theirs inside the game's registries,"
                        + " which hold the game's own data: only a restart takes them out");
            }
        } catch (RuntimeException | LinkageError e) {
            throw new RebuildException("the switch threw: " + e, e);
        }
        SwitchTimes.mark("reopen check");
    }
}
