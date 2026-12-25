package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.concurrent.Pace;
import dev.moon.hotwire.jvm.ThreadCost;
import dev.moon.hotwire.plan.SwitchPlan;
import dev.moon.hotwire.rebuild.TransformerChain;
import dev.moon.hotwire.redefine.DueCoroutines;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.SaveHooks;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.AsyncLogging;
import dev.moon.hotwire.registration.CopiedEvents;
import dev.moon.hotwire.registration.ElementLook;
import dev.moon.hotwire.registration.FieldReferences;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.GeneratedWrappers;
import dev.moon.hotwire.registration.ImageReaders;
import dev.moon.hotwire.registration.LogAppenders;
import dev.moon.hotwire.registration.OneConfigModCards;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.SodiumSettingsPages;
import dev.moon.hotwire.registration.UncaughtHandlers;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.FreezeDump;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.Report;
import dev.moon.hotwire.report.SwitchFaults;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.seam.Reloads;
import dev.moon.hotwire.seam.SwitchUnits;
import dev.moon.hotwire.switching.CheckedResult;
import dev.moon.hotwire.switching.HoldBudgetException;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.OffChecker;
import dev.moon.hotwire.switching.PlayerMessages;
import dev.moon.hotwire.switching.SwitchTimes;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SwitchRunner {
    private static final String ONECONFIG = "org.polyfrost.oneconfig.";
    private static final Logger LOGGER = LoggerFactory.getLogger(SwitchRunner.class);

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    private final AtomicInteger worldsOpened = new AtomicInteger();
    private int worldsForgotten;
    private final ModSwitcher switcher;

    private final ReentrantLock switching = new ReentrantLock();
    private final OffChecker offChecker;
    private final GameReports reports;
    private final ModTripwire tripwire;
    private final FieldReferences fieldReferences;
    private final AsyncLogging logging;
    private final GeneratedWrappers wrappers;
    private final SwitchUnits units;
    private final InstalledMods installed;
    private final Reloads reloads = Games.getNow().getReloads();
    private final SodiumSettingsPages sodiumPages = new SodiumSettingsPages();
    private final @Nullable TransformerChain chain;

    private final List<Step> firstOut;
    private final List<Step> lastOut;
    private final List<Step> backIn;

    private volatile Consumer<ModSwitcher.Result> afterOff = result -> { };
    private long flipsSeen = HandlerGuards.getChunkFlips();
    private volatile Consumer<List<String>> beforeOn = order -> { };

    private volatile Consumer<Predicate<String>> waitingEntrypoints = on -> { };
    private static final int MOST_SEARCHES = 8;

    private final Map<String, Integer> searchesFor = new ConcurrentHashMap<>();

    private final Set<String> lateFor = ConcurrentHashMap.newKeySet();

    private final Set<String> takeDue = ConcurrentHashMap.newKeySet();

    private final Map<String, List<String>> calledDuring = new ConcurrentHashMap<>();

    private final Map<String, String> searched = new ConcurrentHashMap<>();

    @SuppressWarnings("ThreadPriorityCheck")
    private final ExecutorService looking = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("hotwire-look").daemon().priority(Thread.MIN_PRIORITY).factory());

    private final AtomicBoolean preloading = new AtomicBoolean();

    public SwitchRunner(ModSwitcher switcher, OffChecker offChecker, GameReports reports, ModTripwire tripwire,
            FieldReferences fieldReferences, AsyncLogging logging, GeneratedWrappers wrappers, SwitchUnits units,
            InstalledMods installed, @Nullable TransformerChain chain) {
        this.switcher = switcher;
        this.offChecker = offChecker;
        this.reports = reports;
        this.tripwire = tripwire;
        this.fieldReferences = fieldReferences;
        this.logging = logging;
        this.wrappers = wrappers;
        this.units = units;
        this.installed = installed;
        this.chain = chain;
        this.firstOut = this.listFirstOut();
        this.lastOut = this.listLastOut();
        this.backIn = this.listBackIn();

        ElementLook.watchSwitches(switcher::isBusy);

        Pace.watch(() -> !switcher.isBusy() && Games.getNow().getWorld() != null
                && !Games.getNow().isHotwireShown());

        switcher.setAfterStopListeners(() -> {
            Games.getNow().runOnGameAndWait(() -> { });
            this.reloads.awaitIdle();
        });
        switcher.readAheadWith(order -> {
            fieldReferences.readAhead(order, switcher::isOn);
            tripwire.readAhead(order);
            wrappers.readAhead(order);
            units.readModelsAhead(order);

            ElementLook.findAhead(fieldReferences, order, switcher::isOn);
        });
    }

    private @Nullable String findWhyNextStart(List<String> wired, Map<String, List<String>> content) {
        if (!content.isEmpty()) {
            return "the game's registries hold " + content;
        }
        String transforms = TransformerChain.findUnpassable(wired);
        if (transforms != null) {
            return "every class the game loads goes through " + transforms + "'s transformer, which only a start"
                    + " leaves out";
        }
        SwitchTimes.mark("plan: content");
        Map<String, String> inEntities = this.findEntityHolders(wired);
        SwitchTimes.mark("plan: entities");
        if (!inEntities.isEmpty()) {
            return "the world's entities hold objects of " + inEntities;
        }
        Map<String, String> saveHooks = SaveHooks.findStopped(wired);
        if (!saveHooks.isEmpty()) {
            return "the world's saves would lose what their hooks write " + saveHooks;
        }
        String drawing = this.units.findDrawingMod(wired);
        return drawing == null ? null
                : "the game draws through " + drawing + "'s GPU device, made once when the game starts";
    }

    public Map<String, String> findEntityHolders(Collection<String> mods) {
        return this.units.findEntityHolders(mods, this.fieldReferences::hasReached);
    }

    private record Step(Consumer<List<String>> work, @Nullable String mark) {
        void run(List<String> ids) {
            this.work.accept(ids);
            if (this.mark != null) {
                SwitchTimes.mark(this.mark);
            }
        }
    }

    private static Step step(Consumer<List<String>> work) {
        return new Step(work, null);
    }

    private List<Step> listFirstOut() {
        return List.of(

                step(LoaderModList::hide),
                step(this.units::takeOutPlugins),
                step(ids -> {
                    if (this.chain != null) {
                        this.chain.passBy(ids);
                    }
                }),
                step(CrashGuard::onSwitched),
                step(LogAppenders::takeOut),
                step(ImageReaders::takeOut),
                new Step(this.units::takeOutSounds, "first removals"),
                new Step(this.units::takeOutReloadedLists, "checked lists"),
                step(this.units::takeOutOptions),
                new Step(ids -> this.units.chooseCursorAgainFor(this.switcher.findPatchedBy(ids)),
                        "removals: cursor"),

                step(ids -> {
                    if (!LifecycleListeners.isAnsweringOffFrom(ONECONFIG)) {
                        this.units.takeOutHuds(ids);
                        OneConfigModCards.takeOut(ids);
                    }
                }),
                new Step(this.sodiumPages::takeOut, "removals: huds"),
                new Step(CopiedEvents::takeOut, "removals: events"),
                new Step(this.units::takeOutNetworkHandlers, "removals: network"),
                new Step(this.units::takeOutRendererProviders, "removals: renderer providers"),
                new Step(this.units::takeOutTasks, "removals: tasks"),
                new Step(ids -> this.units.takeOutCommands(id -> ids.contains(id) || !this.switcher.isOn(id)),
                        "removals: commands"),
                new Step(this.logging::takeOut, "removals"));
    }

    private List<Step> listLastOut() {
        return List.of(
                step(this.units::takeOutWorldWrappers),
                step(this.units::takeOutGlfwCallbacks),
                step(this.units::takeOutGameModes),
                step(UncaughtHandlers::takeOut),
                new Step(this.units::takeOutAttachments, "world wrappers"),
                new Step(this.wrappers::takeOut, "generated wrappers"),

                new Step(ids -> this.fieldReferences.takeOut(ids, id -> !ids.contains(id) && this.switcher.isOn(id)),
                        "field references"),
                new Step(this.units::unwrapModels, "models"));
    }

    private List<Step> listBackIn() {
        return List.of(
                step(order -> order.forEach(LoaderModList::show)),

                step(this.units::putBackPlugins),
                step(this.fieldReferences::putBackElements),
                step(this.fieldReferences::takeRevealedBy),
                step(this.units::putBackTasks),
                step(order -> this.units.putBackTakes(order, this.switcher::isOn)),
                step(this.units::putBackGlfwCallbacks),
                step(this.units::giveBackAttachments),
                step(order -> this.units.chooseCursorAgainFor(this.switcher.findPatchedBy(order))),
                step(this.logging::putBack),
                new Step(this.wrappers::putBack, "put back"),
                new Step(this.fieldReferences::putBack, "field references"));
    }

    public ModTripwire getTripwire() {
        return this.tripwire;
    }

    public boolean isInitialized(Class<?> type) {
        return this.fieldReferences.isInitialized(type);
    }

    public ModSwitcher getSwitcher() {
        return this.switcher;
    }

    public void onWorldOpened() {
        this.worldsOpened.incrementAndGet();
        this.looking.execute(this::forgetClosedWorld);
    }

    public int getWorldsOpened() {
        return this.worldsOpened.get();
    }

    private void forgetClosedWorld() {
        int opened = this.worldsOpened.get();
        if (opened != this.worldsForgotten && !this.switcher.isBusy()) {
            this.worldsForgotten = opened;
            this.fieldReferences.forgetClosedWorld();
        }
    }

    public String measureLooks(int times, long gapMillis, boolean first) throws InterruptedException {
        List<String> took = new ArrayList<>();
        List<Long> running = new ArrayList<>();
        List<Long> made = new ArrayList<>();
        com.sun.management.ThreadMXBean counts = THREADS instanceof com.sun.management.ThreadMXBean own ? own : null;
        for (int at = 0; at < times; at++) {
            long began = System.nanoTime();
            long ran = THREADS.getCurrentThreadCpuTime();
            long allocated = counts == null ? 0 : counts.getCurrentThreadAllocatedBytes();
            if (first) {
                ElementLook.forgetWorldLooked();
            }
            ElementLook.findAheadWhole(this.fieldReferences, List.of(), this.switcher::isOn);
            long cpu = (THREADS.getCurrentThreadCpuTime() - ran) / 1_000_000;
            long megabytes = counts == null ? -1 : (counts.getCurrentThreadAllocatedBytes() - allocated) >> 20;
            running.add(cpu);
            made.add(megabytes);
            took.add((System.nanoTime() - began) / 1_000_000 + "/" + cpu + " ms " + megabytes + " MB");
            Thread.sleep(gapMillis);
        }
        return took + ", median " + running.stream().sorted().toList().get(times / 2) + " ms running, "
                + made.stream().sorted().toList().get(times / 2) + " MB allocated";
    }

    public void takeStillCalled(String mod, List<String> first) {
        if (first.isEmpty() || this.searchesFor.merge(mod, 1, Integer::sum) > MOST_SEARCHES) {
            return;
        }
        BooleanSupplier stale = () -> this.switcher.isBusy() || this.switcher.isOn(mod);
        this.looking.execute(() -> {
            if (this.switcher.isOn(mod)) {
                return;
            }
            if (this.switcher.isBusy()) {
                this.calledDuring.put(mod, first);
                this.searched.put(mod, "waiting for the switch to end");
                return;
            }
            try {
                SeenUses seen = ModPolicy.getSeenUses();
                int taken = this.fieldReferences.takeStillCalled(mod, first, this.switcher::isOn, stale,
                        seen == null ? Set.of() : seen.findUsersOf(mod));
                boolean unsearched = !this.hasSearched(mod);
                this.searched.put(mod, taken + " taken out");

                if (taken > 0 || unsearched) {
                    Tripwire.listenAgain(mod);
                }
            } catch (RuntimeException | LinkageError e) {
                if (!this.hasSearched(mod)) {
                    Tripwire.listenAgain(mod);
                }
                this.searched.put(mod, "failed");
                LOGGER.warn("[Hotwire] what still holds {}'s {} could not be taken out", mod, first.getFirst(), e);
            }
        });
    }

    public boolean hasSearched(String mod) {
        String came = this.searched.get(mod);
        return came != null && !came.startsWith("waiting");
    }

    public String findSearched(String mod) {
        return this.searched.getOrDefault(mod, "none");
    }

    private void takeLate() {
        List<String> stillOff = this.lateFor.stream().filter(id -> !this.switcher.isOn(id)).toList();
        this.lateFor.retainAll(stillOff);
        this.takeDue.retainAll(stillOff);
        if (stillOff.isEmpty() || this.switcher.isBusy()) {
            return;
        }
        try {
            IdentityHashMap<Object, Integer> before = this.fieldReferences.countNotedTakesOf(stillOff);
            long start = System.nanoTime();
            if (!ElementLook.findAheadWhole(this.fieldReferences, stillOff, this.switcher::isOn)) {
                return;
            }
            int added = 0;
            for (Map.Entry<Object, Integer> noted : this.fieldReferences.countNotedTakesOf(stillOff).entrySet()) {
                Integer had = before.get(noted.getKey());
                added += had == null ? noted.getValue() : Math.max(0, noted.getValue() - had);
            }
            LOGGER.info("[Hotwire] the look after the off of {} took {} ms and noted {} takes the notes lacked at"
                    + " it", stillOff, (System.nanoTime() - start) / 1_000_000, added);

            boolean due = added > 0 || stillOff.stream().anyMatch(this.takeDue::contains);
            boolean taken = !due;
            if (due && this.switching.tryLock()) {
                try {
                    if (!this.switcher.isBusy()) {
                        this.fieldReferences.takeOutElementsAgain(stillOff, this.switcher::isOn);
                        taken = true;
                    }
                } finally {
                    this.switching.unlock();
                }
            }
            if (taken) {
                this.lateFor.removeAll(stillOff);
                this.takeDue.removeAll(stillOff);
            } else {
                this.takeDue.addAll(stillOff);
            }
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] what the look came to late of {} could not be taken out", stillOff, e);
        }
    }

    public void prepareAhead(List<String> ids, boolean off) {
        AheadWork.ask();
        if (off) {
            List<String> order = this.switcher.planOff(ids).order();
            if (!this.units.findWorldContent(order).isEmpty() || !SaveHooks.findStopped(order).isEmpty()
                    || this.units.findDrawingMod(order) != null) {
                return;
            }
        }
        this.switcher.prepareAhead(ids, off);
    }

    public void preloadStatics(Instrumentation instrumentation) {
        if (this.preloading.compareAndSet(false, true)) {
            Fields.preloadStatics(instrumentation, () -> this.preloading.set(false));
        }
    }

    public void lookAheadForAll() {
        this.looking.execute(() -> Pace.run(() -> {
            this.forgetClosedWorld();
            if (this.switcher.isBusy()) {
                return;
            }
            if (isHeapNearlyFull()) {
                LOGGER.info("[Hotwire] no look ahead: the game's memory is nearly full, and a switch reads what it"
                        + " needs when it is asked");
                return;
            }
            ThreadCost look = new ThreadCost();
            ElementLook.findAheadForAll(this.fieldReferences, this.switcher::isOn);
            LOGGER.info("[Hotwire] the look ahead for every mod took {}", look);
            ThreadCost pools = new ThreadCost();
            int read = this.fieldReferences.readPoolsAhead();
            LOGGER.info("[Hotwire] what {} loaded classes name was read ahead in {}", read, pools);
            ThreadCost owners = new ThreadCost();
            this.tripwire.findOwnersAhead();
            LOGGER.info("[Hotwire] whose each loaded class is was asked ahead in {}", owners);
        }));
    }

    private static boolean isHeapNearlyFull() {
        long left = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage after = pool.getType() == MemoryType.HEAP ? pool.getCollectionUsage() : null;
            if (after != null) {
                left += after.getUsed();
            }
        }
        return left > Runtime.getRuntime().maxMemory() / 10 * 9;
    }

    public void prepareLook() {
        ThreadCost warm = new ThreadCost();
        ElementLook.prepareAhead(this.fieldReferences, this.switcher::isOn);
        LOGGER.info("[Hotwire] the look's warm-up took {}", warm);
    }

    public void setAfterOff(Consumer<ModSwitcher.Result> afterOff) {
        this.afterOff = afterOff;
    }

    public void setBeforeOn(Consumer<List<String>> beforeOn) {
        this.beforeOn = beforeOn;
    }

    public void setWaitingEntrypoints(Consumer<Predicate<String>> waitingEntrypoints) {
        this.waitingEntrypoints = waitingEntrypoints;
    }

    public CheckedResult turnOff(List<String> ids) {
        return this.runSwitch(ids, true);
    }

    public CheckedResult takeBackFailedStart(List<String> ids) {
        ENTRIES_STAY.set(true);
        try {
            return this.turnOff(ids);
        } finally {
            ENTRIES_STAY.remove();
        }
    }

    public boolean isOn(String mod) {
        return this.switcher.isOn(mod);
    }

    public CheckedResult turnOffQuietly(String mod) {
        return runQuietly(() -> this.turnOff(List.of(mod)));
    }

    public CheckedResult turnOn(List<String> ids) {
        return this.runSwitch(ids, false);
    }

    private CheckedResult runSwitch(List<String> ids, boolean off) {
        AheadWork.beginSwitch();
        LOGGER.info("[Hotwire] turning {} {}", off ? "off" : "on", ids);
        ActionJournal.Entry journal = ActionJournal.get().begin(off ? ActionJournal.Action.OFF
                : ActionJournal.Action.ON, ids);
        SwitchTimes.begin();
        FreezeDump.onSwitchBegun((off ? "the off of " : "the on of ") + ids.size()
                + (ids.size() == 1 ? " mod, " : " mods, ")
                + String.join(", ", ids.subList(0, Math.min(8, ids.size()))) + (ids.size() > 8 ? " and more" : ""));
        this.units.takeRegistryKeysOnce();
        this.switching.lock();
        this.switcher.setBusy(true);
        this.reports.onBegun(off ? Report.Operation.OFF : Report.Operation.ON, String.join(", ", ids));
        CheckedResult result = null;
        LifecycleListeners.begin();
        try {
            result = off ? this.runTimedOff(ids) : this.runOnWithContent(ids);
            SwitchTimes.mark("told");

            if (off && !QUIET.get()) {
                this.afterOff.accept(result.result());
                SwitchTimes.mark("after off");
            }
            return result;
        } finally {
            FreezeDump.onSwitchEnded();
            LifecycleListeners.end(this.switcher::isOn);
            SwitchTimes.mark("listeners told");

            this.units.onCommandsWatched();

            if (!off && result != null) {
                this.waitingEntrypoints.accept(this.switcher::isOn);
                runWaitingSetups(this.switcher::isOn);
                SwitchTimes.mark("waiting setups");
            }
            this.tripwire.closeRide();
            SwitchTimes.mark("ride closed");
            if (off) {
                this.reloads.forgetPausedReload();
            } else {
                this.reloads.endAssetWait();
            }
            this.reports.onEnded();
            if (result != null) {
                List<String> changed = result.result() instanceof ModSwitcher.Result.Done done ? done.plan().order()
                        : List.copyOf(ids);
                if (!off) {
                    this.reloads.runAfterReload(() -> Games.getNow().runOnGameAndWait(
                            () -> this.fieldReferences.findPipelineTables(changed).run()));
                }

                SodiumSettingsPages.buildAgainFor(this.switcher.findPatchedBy(changed));
            }

            this.switcher.hideProgress();
            this.switcher.setBusy(false);
            this.switching.unlock();
            if (!this.lateFor.isEmpty()) {
                this.looking.execute(this::takeLate);
            }
            for (String mod : List.copyOf(this.calledDuring.keySet())) {
                List<String> first = this.calledDuring.remove(mod);
                if (first != null) {
                    this.takeStillCalled(mod, first);
                }
            }
            SwitchTimes.mark("progress hidden");
            SwitchTimes.end((off ? "the off of " : "the on of ") + ids);
            endJournal(journal, result);
            AheadWork.ask();
        }
    }

    private static void endJournal(ActionJournal.Entry journal, @Nullable CheckedResult result) {
        if (result == null) {
            journal.endThrown();
        } else {
            journal.endSwitch(result.result(), result.check() instanceof Report.OffCheck.PartlyOff);
        }
    }

    private CheckedResult runTimedOff(List<String> ids) {
        if (ids.stream().anyMatch(this.switcher::isOn)) {
            this.reloads.awaitIdle();
        }
        SwitchTimes.mark("reloads under way");

        SwitchPlan plan = this.switcher.planOff(ids);
        SwitchTimes.mark("plan: order");
        this.units.rememberPluginAnswers(plan.order());
        SwitchTimes.mark("plan: plugin answers");

        List<String> wired = plan.isRefused() ? List.of() : plan.order();

        this.units.markCommandsGoingOff(id -> wired.contains(id) || !this.switcher.isOn(id));

        Map<String, List<String>> found = this.units.findWorldContent(wired);

        boolean stays = ENTRIES_STAY.get() && !found.isEmpty()
                && !(this.units.canContentLeave(found) && Games.getNow().getWorld() == null);
        if (stays) {
            LOGGER.info("[Hotwire] the entries a failed start put in the game's registries stay until a restart: {}",
                    found);
        }
        Map<String, List<String>> registered = stays ? Map.of() : found;

        boolean leaves = !registered.isEmpty() && this.units.canContentLeave(registered);
        if (leaves && Games.getNow().getWorld() != null) {
            String why = "the game's registries hold " + registered
                    + ". The world is saved and opened again without them";
            LOGGER.info("[Hotwire] the off of {} takes a reopen: {}", ids, why);
            return new CheckedResult(new ModSwitcher.Result.Failed(plan, RebuildException.ofWorldBuilt(why)),
                    new Report.OffCheck.NotRun(), List.of());
        }
        String onWire = this.units.findOnWire(wired);
        if (onWire != null) {
            String why = "the connection to the server reads its packets through " + onWire
                    + "'s handler. The server is left, and joined again without it";
            LOGGER.info("[Hotwire] the off of {} takes a reopen: {}", ids, why);
            return new CheckedResult(new ModSwitcher.Result.Failed(plan, RebuildException.ofWorldBuilt(why)),
                    new Report.OffCheck.NotRun(), List.of());
        }

        Object server = Games.getNow().findWorldServer();
        String serving = server == null ? null : Owners.findModOf(server.getClass());
        if (serving != null && wired.contains(serving)) {
            String why = "the open world runs on " + serving + "'s own server. The world is left first";
            LOGGER.info("[Hotwire] the off of {} takes a reopen: {}", ids, why);
            return new CheckedResult(new ModSwitcher.Result.Failed(plan, RebuildException.ofWorldBuilt(why)),
                    new Report.OffCheck.NotRun(), List.of());
        }
        String why = this.findWhyNextStart(wired, leaves ? Map.of() : registered);
        if (why != null) {
            LOGGER.info("[Hotwire] the off of {} waits for the next start: {}", ids, why);
            return new CheckedResult(new ModSwitcher.Result.Failed(plan, RebuildException.ofRestartOnly(why)),
                    new Report.OffCheck.NotRun(), List.of());
        }

        if (leaves) {
            try {
                this.units.removeContent(wired);
            } catch (RuntimeException e) {
                LOGGER.error("[Hotwire] the content of {} could not leave the registries; it is put back", wired, e);
                this.units.restoreContent(wired);
                return new CheckedResult(new ModSwitcher.Result.Failed(plan, RebuildException.ofRestartOnly(
                        "the game's registries would not let go of " + registered + ": " + e)),
                        new Report.OffCheck.NotRun(), List.of());
            }
        }

        if (!wired.isEmpty()) {
            this.tripwire.wireCoroutines(wired);
        }

        boolean closing = CloseGuard.isBegun();
        AtomicReference<@Nullable String> stuck = new AtomicReference<>();
        if (!closing) {
            Tripwire.runAsHotwire(() -> stuck.set(LifecycleListeners.prepareOff(wired)));
        }
        String refusal = closing ? "the game is closing" : stuck.get();
        if (refusal != null) {
            if (closing) {
                LOGGER.info("[Hotwire] the off of {} is not done: the game is closing", ids);
            } else {
                LOGGER.warn("[Hotwire] the off of {} is refused: {}", ids, refusal);
            }
            if (leaves) {
                this.units.restoreContent(wired);
            }
            this.tripwire.unwire(wired);
            return new CheckedResult(new ModSwitcher.Result.Failed(plan, new RebuildException(refusal)),
                    new Report.OffCheck.NotRun(), List.of());
        }

        if (!wired.isEmpty()) {
            this.reloads.awaitIdle();
            this.tripwire.armEarly(wired, this.switcher.findPatchedBy(wired));
        }
        SwitchTimes.mark("plan");

        if (!plan.isRefused() && wired.isEmpty()) {
            return this.checkAndReport(this.switcher.turnOff(ids));
        }
        if (!plan.isRefused()) {
            this.switcher.showBegun(plan, Lang.get("hotwire.progress.preparing"));

            if (!ElementLook.lookForOff(this.fieldReferences, wired, this.switcher::isOn)) {
                this.lateFor.addAll(wired);
            }
            SwitchTimes.mark("look: notes");
        }

        ModSwitcher.Result result;
        AtomicReference<List<String>> out = new AtomicReference<>();
        Tripwire.beginOff(wired);
        this.units.readModelsAheadUnlessStanding(wired);
        this.units.readShadersBefore(this.switcher.findChangedBy(wired));
        this.reloads.onGoingOff(wired);
        Runnable emptyPipelines = this.fieldReferences.findPipelineTables(wired);
        try {
            result = this.switcher.turnOff(ids, order -> {
                out.set(order);
                Runnable release = Games.getNow().hold();
                try {
                    this.takeOut(order);
                    emptyPipelines.run();

                    this.units.compileShadersAgainFor(this.switcher.findChangedBy(order));
                    this.units.rebuildPipelinesHolding(order);
                } finally {
                    release.run();
                }
            });
        } finally {
            Tripwire.pause(false);
            Tripwire.endOff(wired);
            ElementLook.endOff();
        }
        if (!(result instanceof ModSwitcher.Result.Done)) {
            List<String> order = out.get();
            if (order != null) {
                this.back(order);
            }
            if (leaves) {
                this.units.restoreContent(wired);
            }
            this.tripwire.unwire(wired);
            if (this.switcher.hasMoreAlong(ids, result)) {
                return this.runTimedOff(ids);
            }
        }
        if (result instanceof ModSwitcher.Result.Done done) {
            List<String> stayed = wired.stream().filter(id -> !done.plan().order().contains(id)).toList();
            if (!stayed.isEmpty()) {
                this.tripwire.unwire(stayed);

                if (leaves) {
                    this.units.restoreContent(stayed);
                }
            }
            ElementLook.checkAfterOff(this.fieldReferences, done.plan().order(), this.switcher::isOn);
        }
        try {
            return this.checkAndReport(result);
        } finally {
            if (result instanceof ModSwitcher.Result.Done done) {
                this.tripwire.armLater(done.plan().order(), id -> !this.switcher.isOn(id),
                        this.units::takeOutTasksAgain);
            }
        }
    }

    private static final ThreadLocal<Boolean> QUIET = ThreadLocal.withInitial(() -> false);

    private static final ThreadLocal<Boolean> ENTRIES_STAY = ThreadLocal.withInitial(() -> false);

    private static final ThreadLocal<Boolean> UNTOLD = ThreadLocal.withInitial(() -> false);

    public static <T> T runUntold(Supplier<T> work) {
        UNTOLD.set(true);
        try {
            return work.get();
        } finally {
            UNTOLD.set(false);
        }
    }

    public static <T> T runQuietly(Supplier<T> work) {
        QUIET.set(true);
        try {
            return work.get();
        } finally {
            QUIET.set(false);
        }
    }

    private void showTimeNotice(ModSwitcher.Result.Done done) {
        List<String> order = done.plan().order();
        if (order.isEmpty()) {
            return;
        }
        boolean off = done.plan().direction() == SwitchPlan.Direction.OFF;
        String seconds = String.format(Locale.ROOT, "%.1f", done.millis() / 1000.0);
        String title = order.size() == 1 ? this.installed.nameOf(order.getFirst())
                : Lang.get("hotwire.notice.many", order.size());
        String detail = done.millis() < PlayerMessages.INSTANT_MILLIS
                ? Lang.get(off ? "hotwire.notice.off_instant" : "hotwire.notice.on_instant")
                : Lang.get(off ? "hotwire.notice.off" : "hotwire.notice.on", seconds);
        Notices.show(off ? Notice.ofDone(title, detail) : Notice.ofOn(title, detail));
    }

    private void takeOut(List<String> ids) {
        try {
            this.firstOut.forEach(step -> step.run(ids));
        } catch (RuntimeException | LinkageError e) {
            this.onTakeOutThrown(ids, e);
        }

        Tripwire.hold(ids);
        ids.forEach(Tripwire::watch);

        this.tripwire.watchNow(ids);
        this.units.onCommandsWatched();
        Tripwire.pause(true);
        SwitchTimes.mark("tripwire");
        try {
            this.lastOut.forEach(step -> step.run(ids));
        } catch (RuntimeException | LinkageError e) {
            this.onTakeOutThrown(ids, e);
        }
        this.units.clearParticlesOf(ids);
        if (this.units.takeRenderersChanged()) {
            this.reloads.reloadForRenderers(false);
        }
    }

    private void onTakeOutThrown(List<String> ids, Throwable e) {
        if (e instanceof HoldBudgetException budget) {
            LOGGER.warn("[Hotwire] the hold's budget ran out while {}'s objects were taken out: it is put back"
                    + " and the switch refused", ids);
            this.putBackAll(ids);
            throw budget;
        }
        LOGGER.error("[Hotwire] what {} left in others could not all be taken out", ids, e);
    }

    public boolean hasWorldContent(List<String> ids) {
        return !this.units.findWorldContent(this.switcher.planOff(ids).order()).isEmpty();
    }

    public Set<String> findWithWorldContent(List<String> ids) {
        return this.units.findWorldContent(ids).keySet();
    }

    public boolean hasLeavingContent(List<String> ids) {
        Map<String, List<String>> content = this.units.findWorldContent(this.switcher.planOff(ids).order());
        return !content.isEmpty() && this.units.canContentLeave(content);
    }

    private CheckedResult runOnWithContent(List<String> ids) {
        SwitchPlan asked = this.switcher.planOn(ids);
        if (asked.isRefused() || !this.units.isContentOut(asked.order())) {
            return this.runTimedOn(ids);
        }
        if (Games.getNow().getWorld() != null) {
            String why = "the game's registries take back what " + asked.order() + " registered. The world is saved"
                    + " and opened again with them";
            LOGGER.info("[Hotwire] the on of {} takes a reopen: {}", ids, why);
            return new CheckedResult(new ModSwitcher.Result.Failed(asked, RebuildException.ofWorldBuilt(why)),
                    new Report.OffCheck.NotRun(), List.of());
        }
        return this.runTimedOn(ids);
    }

    private CheckedResult runTimedOn(List<String> ids) {
        SwitchPlan asked = this.switcher.planOn(ids);
        if (!asked.isRefused()) {
            this.switcher.showBegun(asked, Lang.get("hotwire.progress.preparing"));
        }

        if (asked.isRefused() || (!asked.order().isEmpty() && !this.switcher.isOnForReopen(asked.order()))) {
            this.reloads.awaitIdle();
        }
        SwitchTimes.mark("off's reload ended");
        ElementLook.giveWay();
        SwitchTimes.mark("look gave way");
        Tripwire.pause(true);
        Tripwire.noteComingOn(ids);
        try {
            SwitchPlan coming = this.switcher.planOn(ids);
            SwitchTimes.mark("plan");

            Deque<Consumer<List<String>>> undo = new ConcurrentLinkedDeque<>();
            Runnable dropPutBack = () -> { };
            boolean toReopen = !coming.isRefused() && this.switcher.isOnForReopen(coming.order());
            boolean contentBack = false;
            if (!coming.isRefused() && !toReopen) {
                this.tripwire.offerDisarm(coming.order());

                undo.push(stillOff -> {
                    Tripwire.hold(stillOff);
                    this.tripwire.watchNow(stillOff);
                });
                SwitchTimes.mark("disarm");
                this.beforeOn.accept(coming.order());
                SwitchTimes.mark("before on");

                coming.order().forEach(LoaderModList::show);
                undo.push(LoaderModList::hide);
                this.units.putBackPlugins(coming.order());
                undo.push(this.units::takeOutPlugins);
                SwitchTimes.mark("plugins back");

                contentBack = this.units.isContentOut(coming.order());
                if (contentBack) {
                    this.units.restoreContent(coming.order());
                    undo.push(this.units::removeContent);
                    SwitchTimes.mark("content back");
                }
                dropPutBack = Games.getNow().runAtNextHold(() -> {
                    this.fieldReferences.putBackElements(coming.order());

                    undo.push(stillOff -> Games.getNow().runUnbudgeted(() -> {
                        this.fieldReferences.takeOutElementsAgain(stillOff, this.switcher::isOn);
                        return null;
                    }));
                });
            }
            SwitchTimes.mark("put back queued");

            this.reloads.awaitAssets(coming.order());
            this.reloads.onComingOn(coming.order());
            ModSwitcher.Result result;
            AtomicBoolean allBack = new AtomicBoolean();
            try {
                result = this.switcher.turnOn(ids, order -> {
                    allBack.set(true);
                    this.back(order);
                });
            } finally {
                this.reloads.onComingOn(List.of());

                dropPutBack.run();
            }
            if (result instanceof ModSwitcher.Result.Done) {
                CrashGuard.onBackOn(coming.order());
                if (this.chain != null) {
                    this.chain.forgetLoadedWhileOff();
                }
            } else if (!coming.isRefused() && !toReopen) {
                List<String> stillOff = coming.order().stream().filter(id -> !this.switcher.isOn(id)).toList();
                if (allBack.get()) {
                    Games.getNow().runUnbudgeted(() -> {
                        this.takeOutAgain(stillOff);
                        return null;
                    });

                    if (contentBack) {
                        this.units.removeContent(stillOff);
                    }
                } else {
                    for (Consumer<List<String>> one = undo.poll(); one != null; one = undo.poll()) {
                        one.accept(stillOff);
                    }
                }
            }
            SwitchTimes.mark("taken out again");
            return this.checkAndReport(result);
        } finally {
            Tripwire.noteComingOn(List.of());
            Tripwire.pause(false);
        }
    }

    private void takeOutAgain(List<String> stillOff) {
        Tripwire.beginOff(stillOff);
        try {
            Runnable release = Games.getNow().hold();
            try {
                this.takeOut(stillOff);
            } finally {
                release.run();
            }
        } finally {
            Tripwire.endOff(stillOff);
        }
        this.tripwire.armLater(stillOff, id -> !this.switcher.isOn(id), this.units::takeOutTasksAgain);
    }

    private static void runWaitingSetups(Predicate<String> on) {
        if (!InitHookRuns.hasWaiting()) {
            return;
        }
        Runnable release = Games.getNow().hold();
        try {
            InitHookRuns.runWaiting(on, Games.getNow()::runOnGameAndWait);
        } finally {
            release.run();
        }
    }

    private void back(List<String> order) {
        try {
            this.putBackAll(order);
        } finally {
            Tripwire.release(order);
            DueCoroutines.resume(order);
        }
    }

    private void putBackAll(List<String> order) {
        Games.getNow().runUnbudgeted(() -> {
            this.putBackAllNow(order);
            return null;
        });
    }

    private void putBackAllNow(List<String> order) {
        if (this.chain != null) {
            this.chain.runAgain(order);
        }

        Runnable release = Games.getNow().hold();
        try {
            for (Step step : this.backIn) {
                try {
                    step.run(order);
                } catch (RuntimeException | LinkageError e) {
                    LOGGER.error("[Hotwire] what {} had out could not all be put back", order, e);
                }
            }
            boolean isPackGone = this.reloads.hasPackGone(order);
            if (this.units.takeRenderersChanged() || isPackGone) {
                this.reloads.reloadForRenderers(isPackGone);
            }
            this.reloads.restoreTrimmed(order);
        } finally {
            release.run();
        }
        try {
            this.tripwire.disarmQuietly(order);
        } catch (RebuildException e) {
            LOGGER.warn("[Hotwire] {} could not be put back as they were before the off", order, e);
        }
    }

    CheckedResult checkAndReport(ModSwitcher.Result result) {
        Report.OffCheck check = new Report.OffCheck.NotRun();
        boolean off = result.plan().direction() == SwitchPlan.Direction.OFF;

        if (off && result instanceof ModSwitcher.Result.Done done && !done.plan().order().isEmpty()) {
            check = this.offChecker.check(done.plan().order(), done.applied());
            SwitchTimes.mark("off check");
        }
        Map<String, Map<String, Integer>> byKind = new HashMap<>();
        result.plan().order().forEach(id -> byKind.put(id, GameRegistrations.getJournal().countByKind(id)));
        if (result instanceof ModSwitcher.Result.Done done) {
            this.reloads.reloadResources(done.applied().newlyBuilt(), done.plan().order(), off);

            long flips = HandlerGuards.getChunkFlips();
            if (flips != this.flipsSeen) {
                this.units.redrawChunks();
            }
            this.flipsSeen = flips;
            SwitchTimes.mark("reload");
            if (off) {
                Games.getNow().runOnGame(() -> {
                    List<String> closed = this.units.closeViews(done.plan().order());
                    if (!closed.isEmpty()) {
                        LOGGER.info("[Hotwire] Closed what the off mods showed: {}", String.join(", ", closed));
                    }
                });
            }
        }
        this.units.checkRegistriesAfter(Set.copyOf(result.plan().order()));
        SwitchTimes.mark("registry check");
        List<Report.Failure> faults = SwitchFaults.take();
        this.reports.reportSwitch(result, this.switcher.getOff(), check, off ? byKind : Map.of(),
                off ? Map.of() : byKind, faults);
        SwitchTimes.mark("report");

        if (result instanceof ModSwitcher.Result.Done done) {
            result = new ModSwitcher.Result.Done(done.plan(), done.applied(), SwitchTimes.getMillisSinceBegin());
            if (!QUIET.get() && !UNTOLD.get()) {
                this.showTimeNotice((ModSwitcher.Result.Done) result);
            }
        }
        return new CheckedResult(result, check, faults);
    }
}
