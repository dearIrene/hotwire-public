package dev.moon.hotwire.engine;

import dev.moon.hotwire.concurrent.Tasks;
import dev.moon.hotwire.dev.DevSession;
import dev.moon.hotwire.redefine.AccessBridge;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.registration.CallerOwner;
import dev.moon.hotwire.registration.MergedMembers;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.CrashBlame;
import dev.moon.hotwire.report.CrashSection;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.Report;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.store.OutdatedNotice;
import dev.moon.hotwire.switching.CheckedResult;
import dev.moon.hotwire.switching.CrashPolicy;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.PlayerMessages;
import dev.moon.hotwire.switching.SwitchHistory;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notices;
import dev.moon.hotwire.ui.panels.CrashPanel;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CrashGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(CrashGuard.class);
    private static final int FRAMES = 512;

    private static volatile @Nullable Guard guard;

    private static final int MOST_CAUGHT = 200;

    private record Guard(CrashPolicy policy, Set<String> switched, List<String> caught, InstalledMods installed,
            Supplier<@Nullable SwitchRunner> runner, BooleanSupplier offerWanted, UnappliedMixins unapplied,
            Set<String> ownCrashOff) {
    }

    private static final Set<String> AWAITING_ASSETS = ConcurrentHashMap.newKeySet();

    private CrashGuard() {
    }

    public static void awaitAssets(Collection<String> mods) {
        AWAITING_ASSETS.addAll(mods);
    }

    public static void onAssetsIn(Collection<String> mods) {
        AWAITING_ASSETS.removeAll(Set.copyOf(mods));
    }

    public static void onWaitEnded(Collection<String> mods, Collection<String> now) {
        onAssetsIn(mods.stream().filter(mod -> !now.contains(mod)).toList());
    }

    static boolean isAwaitingAssets(String mod) {
        return AWAITING_ASSETS.contains(mod);
    }

    @SuppressWarnings("FutureReturnValueIgnored")

    public static void install(InstalledMods installed, Tasks tasks, Supplier<@Nullable SwitchRunner> runner,
            BiConsumer<String, Boolean> say, BiFunction<String, String, String> writeReport,
            BooleanSupplier antiCrash, BooleanSupplier offerWanted, Predicate<String> inDevelopment,
            UnappliedMixins unapplied, BiConsumer<CrashPolicy.Site, Throwable> onCaught) {
        CrashPolicy[] made = new CrashPolicy[1];
        Set<String> switched = ConcurrentHashMap.newKeySet();
        List<String> said = new CopyOnWriteArrayList<>();

        Set<String> caughtThrows = ConcurrentHashMap.newKeySet();
        Set<String> duringChange = ConcurrentHashMap.newKeySet();

        Map<String, Map.Entry<Boolean, Long>> contentKept = new ConcurrentHashMap<>();
        made[0] = new CrashPolicy(CrashGuard::findModBehind, id -> canLeave(id) && (isTouched(installed, switched, id)
                || ActionJournal.get().isChangeUnderWay() || DataPackFaults.isFaulted(id)
                || (antiCrash.getAsBoolean() && !isKept(mod -> hasWorldContent(runner, mod), id, contentKept))),
                caught -> {
            if (Causes.findInnermost(caught.thrown()) instanceof IllegalAccessError denied
                    && !(ActionJournal.get().isChangeUnderWay() && duringChange.contains(caught.mod()))) {
                LOGGER.info("[Hotwire] what the access bridge holds of what {} could not reach: {}", caught.mod(),
                        new Telemetry.Plain(AccessBridge.describeHeld(denied.getMessage(), Linker.getOpenings())));
            }

            if (unapplied.dropFrom(caught.thrown())) {
                LOGGER.info("[Hotwire] {}'s mixin that could not apply is out of the game's Mixin, so the class it"
                        + " broke loads without it", caught.mod());
            }
            String name = installed.nameOf(caught.mod());
            boolean byAntiCrash = !isTouched(installed, switched, caught.mod());

            if (ActionJournal.get().isChangeUnderWay()) {
                if (duringChange.add(caught.mod())) {
                    Runnable tell = () -> LOGGER.error("[Hotwire] {} threw at {} ({}) while a change of Hotwire's is"
                            + " under way; Hotwire keeps the game going and leaves it on", name, caught.site(),
                            caught.mod(), caught.thrown());

                    if (isThrownBefore(caughtThrows, caught.mod(), caught.thrown())) {
                        Telemetry.runUnsent(tell);
                    } else {
                        tell.run();
                    }
                    Notices.show(Lang.get("hotwire.crash.title"), Lang.get("hotwire.crash.during_change", name, name));
                }
                made[0].onOffFinished(caught.mod(), true);
                return;
            }

            if (isAwaitingAssets(caught.mod())) {
                if (duringChange.add(caught.mod() + " assets")) {
                    LOGGER.info("[Hotwire] {} threw at {} before its assets were in; it stays on", caught.mod(),
                            caught.site(), caught.thrown());
                }
                made[0].onOffFinished(caught.mod(), true);
                return;
            }

            String decision = GameReports.describeTrace(caught.thrown()).value();
            Runnable tell = () -> LOGGER.error("[Hotwire] {} threw at {} ({}); Hotwire keeps the game going and turns"
                    + " it off", name, caught.site(), caught.mod(), caught.thrown());
            if (isOwnThrow(caught.mod(), isUnsent(decision, caught.thrown()), caught.thrown())) {
                Telemetry.runUnsent(tell);
            } else {
                Telemetry.runJudged(CrashBlame.answerOf(decision).name(), tell);
            }
            if (said.size() >= MOST_CAUGHT) {
                said.remove(0);
            }
            said.add(caught.mod() + " at " + caught.site() + ": " + caught.thrown());
            noteThrown(caughtThrows, caught.mod(), caught.thrown());
            ActionJournal.get().noteCaught(decision, CrashBlame.describeFirst(name, caught.site().toString(),
                    caught.thrown()));
            onCaught.accept(caught.site(), caught.thrown());
            SwitchRunner switching = runner.get();
            if (switching == null) {
                made[0].onOffFinished(caught.mod(), false);
                return;
            }
            String why = name + " threw at " + caught.site() + ": " + caught.thrown();
            lastCaughtAt = System.nanoTime();

            if (Games.isStarted()) {
                long framesAt = Games.getNow().countFrames();
                Telemetry.noteCaught(caught.mod(), caught.site(), caught.thrown(),
                        () -> Games.getNow().countFrames() - framesAt);
            }
            if (!switching.isOn(caught.mod())) {
                tasks.submit("report of " + caught.mod() + "'s crash", () -> writeReport.apply(
                        Lang.get("hotwire.report.file.mod_crash", name), why), where -> {
                    String line = Lang.get("hotwire.crash.off_held", name, where);
                    say.accept(line, true);
                    Notices.show(Lang.get("hotwire.crash.title"), OutdatedNotice.addTo(line));
                });
                return;
            }

            if (DataPackFaults.isFaulted(caught.mod())) {
                DataPackFaults.tellStopped(name);
            }
            Notices.show(Lang.get(byAntiCrash ? "hotwire.anti_crash.title" : "hotwire.crash.title"),
                    Lang.get("hotwire.anti_crash.turning_off", name));
            endWhenThrown(made[0], caught.mod(), tasks.submit("turning off " + caught.mod() + " after its crash",
                    () -> turnOffAfterCrash(caught.mod(), () -> switching.turnOffQuietly(caught.mod())), reported -> {
                        if (isWorldBuilt(reported.result())) {
                            endWhenThrown(made[0], caught.mod(), tasks.submit("saving the world and turning off "
                                    + caught.mod() + " after its crash", () -> turnOffAfterCrash(caught.mod(), () -> {
                                        try {
                                            return Games.getNow().reopenAround(
                                                    () -> switching.turnOffQuietly(caught.mod()), false);
                                        } catch (InterruptedException e) {
                                            Thread.currentThread().interrupt();
                                            throw new IllegalStateException("the off was interrupted while the"
                                                    + " world closed or opened", e);
                                        }
                                    }),
                                    reopened -> finish(made[0], caught.mod(), name, reopened.result(), why,
                                            caught.thrown(), installed, say, writeReport, byAntiCrash,
                                            decision, tasks)));
                            return;
                        }
                        finish(made[0], caught.mod(), name, reported.result(), why, caught.thrown(), installed,
                                say, writeReport, byAntiCrash, decision, tasks);
                    }));
        }, inDevelopment, caught -> {
            Place place = findPlace(caught.thrown(), caught.mod());
            DevSession.onCrash(caught.mod(), caught.thrown(), findWhat(caught.thrown()),
                    place == null ? findWhere(caught.thrown(), caught.mod()) : place.words(),
                    place == null ? "" : place.source(), place == null ? 0 : place.line());
        });
        guard = new Guard(made[0], switched, said, installed, runner, offerWanted, unapplied,
                ConcurrentHashMap.newKeySet());
    }

    private static final Map<String, Set<String>> OWN_THROWS = new ConcurrentHashMap<>();

    static boolean isOwnThrow(String mod, boolean unsent, Throwable thrown) {
        String told = describeThrow(thrown);
        if (unsent) {
            OWN_THROWS.computeIfAbsent(mod, id -> ConcurrentHashMap.newKeySet()).add(told);
            return true;
        }
        return OWN_THROWS.getOrDefault(mod, Set.of()).contains(told);
    }

    public static boolean isKnownOwn(Throwable thrown) {
        String told = describeThrow(thrown);
        return OWN_THROWS.values().stream().anyMatch(throwsOf -> throwsOf.contains(told));
    }

    static void noteThrown(Set<String> caught, String mod, Throwable thrown) {
        caught.add(mod + " " + describeThrow(thrown));
    }

    static boolean isThrownBefore(Set<String> caught, String mod, Throwable thrown) {
        return caught.contains(mod + " " + describeThrow(thrown));
    }

    private static String describeThrow(Throwable thrown) {
        Throwable innermost = Causes.findInnermost(thrown);
        StringBuilder told = new StringBuilder(innermost.getClass().getName());
        StackTraceElement[] frames = innermost.getStackTrace();
        for (int at = 0; at < Math.min(3, frames.length); at++) {
            told.append(" < ").append(frames[at].getClassName()).append('.').append(frames[at].getMethodName());
        }
        return told.toString();
    }

    public static boolean isUnsent(String decision, Throwable thrown) {
        if (CrashBlame.answerOf(decision) != CrashBlame.Answer.NOT_OURS) {
            return false;
        }
        Throwable at = thrown;
        for (int deep = 0; at != null && deep < 32; deep++, at = at.getCause()) {
            if ((at instanceof LinkageError && !(at instanceof UnsatisfiedLinkError))
                    || at instanceof VirtualMachineError) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private static void endWhenThrown(CrashPolicy policy, String mod, CompletableFuture<Void> off) {
        off.whenComplete((done, thrown) -> {
            if (thrown != null) {
                policy.onOffFinished(mod, false);
            }
        });
    }

    private static CheckedResult turnOffAfterCrash(String mod,
            Supplier<CheckedResult> off) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.CRASH_OFF, mod);
        CheckedResult result;
        GameReports.setCrashOffUnderWay(true);
        try {
            result = Games.getNow().runUnbudgeted(off);
        } catch (RuntimeException e) {
            journal.endThrown();
            throw e;
        } finally {
            GameReports.setCrashOffUnderWay(false);
        }
        journal.endSwitch(result.result(), result.check() instanceof Report.OffCheck.PartlyOff);
        SwitchHistory.get().recordDone(result.result(), SwitchHistory.Cause.ANTI_CRASH, "");
        return result;
    }

    private static void noteOffer(Guard current, Throwable thrown) {
        if (!current.offerWanted().getAsBoolean() || CrashPolicy.isMachineFailure(thrown) || CrashBlame.answerOf(
                GameReports.describeTrace(thrown).value()) != CrashBlame.Answer.NOT_OURS) {
            return;
        }
        String mod = findModBehind(thrown);
        if (mod != null && canLeave(mod) && !isTouched(current.installed(), current.switched(), mod)
                && !hasWorldContent(current.runner(), mod)) {
            AntiCrashOffer.noteThrow(current.installed().nameOf(mod), thrown);
        }
    }

    private static final long CONTENT_KEPT_NANOS = TimeUnit.SECONDS.toNanos(5);

    static boolean isKept(Predicate<String> ask, String mod, Map<String, Map.Entry<Boolean, Long>> kept) {
        long now = System.nanoTime();
        Map.Entry<Boolean, Long> known = kept.get(mod);
        if (known != null && now - known.getValue() < CONTENT_KEPT_NANOS) {
            return known.getKey();
        }
        boolean has = ask.test(mod);
        kept.put(mod, Map.entry(has, now));
        return has;
    }

    private static boolean hasWorldContent(Supplier<@Nullable SwitchRunner> runner, String mod) {
        SwitchRunner now = runner.get();
        return now == null || now.hasWorldContent(List.of(mod));
    }

    private static boolean isTouched(InstalledMods installed, Set<String> switched, String mod) {
        return installed.isAddedThisSession(mod) || installed.isUpdatedThisSession(mod) || switched.contains(mod);
    }

    private static boolean isWorldBuilt(ModSwitcher.Result result) {
        return result instanceof ModSwitcher.Result.Failed failed && failed.cause().isWorldBuilt();
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private static void finish(CrashPolicy policy, String mod, String name, ModSwitcher.Result result, String why,
            Throwable thrown, InstalledMods installed, BiConsumer<String, Boolean> say,
            BiFunction<String, String, String> writeReport, boolean byAntiCrash, String decision, Tasks tasks) {
        boolean off = !PlayerMessages.isBad(result);
        policy.onOffFinished(mod, off);

        if (off) {
            EngineApi.tellSwitched(EngineApi.toResult(result, why, List.of()));
        }
        Supplier<String> written = () -> writeReport.apply(Lang.get("hotwire.report.file.mod_crash", name), why);

        boolean theirs = byAntiCrash && off && CrashBlame.answerOf(decision) == CrashBlame.Answer.NOT_OURS;
        Guard made = guard;
        if (theirs && made != null) {
            made.ownCrashOff().add(mod);
        }
        Consumer<String> told = where -> {
            String title = Lang.get(byAntiCrash ? "hotwire.anti_crash.title" : "hotwire.crash.title");
            String line;
            if (off) {
                line = byAntiCrash ? (theirs ? Lang.get("hotwire.anti_crash.theirs", name) + " " : "")
                        + Lang.get("hotwire.anti_crash.caught", name)
                        : Lang.get("hotwire.crash.turned_off", name, where);
            } else {
                line = byAntiCrash ? Lang.get("hotwire.anti_crash.not_turned_off", name,
                        PlayerMessages.describe(result, installed::nameOf))
                        : Lang.get("hotwire.crash.not_turned_off", name, PlayerMessages.describe(result,
                                installed::nameOf), where);
            }
            LOGGER.info("[Hotwire] the crash net caught {}'s crash; {}", name, off ? "it is off for this session"
                    : "it could not go off");
            say.accept(line, true);
            Notices.show(title, OutdatedNotice.addTo(line));
            HotwireEngine engine = EngineApi.findEngine();
            if (engine != null) {
                engine.getScreens().offerCaughtCrash(new CrashPanel.Caught(mod, name, title,
                        OutdatedNotice.addTo(line), describeProof(decision, thrown, mod, name), where));
            }
        };

        if (CloseGuard.isBegun()) {
            told.accept(written.get());
        } else {
            tasks.submit("report of " + mod + "'s crash", written, told);
        }
    }

    static String describeProof(String decision, Throwable thrown, String mod, String name) {
        return switch (CrashBlame.answerOf(decision)) {
            case OURS -> Lang.get("hotwire.crash.proof.ours", name);
            case TIED -> Lang.get("hotwire.crash.proof.tied", name);
            case UNTIED -> Lang.get("hotwire.crash.proof.untied", name);
            case NOT_OURS -> {
                Place place = findPlace(thrown, mod);
                yield place == null ? Lang.get("hotwire.crash.proof.unknown", name)
                        : Lang.get("hotwire.crash.proof.mod", name, place.words());
            }
        };
    }

    static String describeProof(Throwable thrown, String mod, String name) {
        return describeProof(GameReports.describeTrace(thrown).value(), thrown, mod, name);
    }

    static String findWhat(Throwable thrown) {
        Throwable inner = Causes.findInnermost(thrown);
        String message = inner.getMessage();
        return inner.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    static String findWhere(Throwable thrown, String mod) {
        Place place = findPlace(thrown, mod);
        if (place != null) {
            return place.words();
        }
        StackTraceElement[] frames = Causes.findInnermost(thrown).getStackTrace();
        return frames.length == 0 ? "" : frames[0].toString();
    }

    record Place(String source, int line, String words) {
    }

    private static @Nullable Place findPlace(Throwable thrown, String mod) {
        Throwable inner = Causes.findInnermost(thrown);
        ClassLoader game = CrashGuard.class.getClassLoader();
        for (StackTraceElement element : findFramesAbove(inner)) {
            Class<?> type;
            try {
                type = Class.forName(element.getClassName(), false, game);
            } catch (ClassNotFoundException | LinkageError e) {
                continue;
            }
            if (mod.equals(Owners.findModOf(type))) {
                String at = element.getFileName() == null || element.getLineNumber() < 0 ? type.getSimpleName()
                        : element.getFileName() + ":" + element.getLineNumber();
                return new Place(element.getClassName(), element.getLineNumber(), at + " in "
                        + element.getMethodName());
            }
            String mixin = MergedMembers.findMixinIn(type, element.getMethodName(), mod);
            if (mixin != null) {
                return new Place(mixin, element.getLineNumber(), mixin.substring(mixin.lastIndexOf('.') + 1)
                        + ".java:" + element.getLineNumber() + " in " + type.getSimpleName());
            }
        }
        return null;
    }

    public static boolean isTurningOff(String mod) {
        Guard made = guard;
        return made != null && made.policy().isTurningOff(mod);
    }

    public static void onBackOn(Collection<String> ids) {
        Guard made = guard;
        if (made != null) {
            ids.forEach(id -> made.policy().onOffFinished(id, true));
            made.ownCrashOff().removeAll(ids);
        }
    }

    public static boolean isOffForOwnCrash(String mod) {
        Guard made = guard;
        return made != null && made.ownCrashOff().contains(mod);
    }

    public static void onSwitched(Collection<String> ids) {
        Guard made = guard;
        if (made != null) {
            made.switched().addAll(ids);
        }
        lastSwitched = List.copyOf(ids);
        lastSwitchedAt = System.nanoTime();
    }

    private static volatile List<String> lastSwitched = List.of();
    private static volatile long lastSwitchedAt;
    private static final long AFTER_SWITCH_NANOS = TimeUnit.SECONDS.toNanos(30);

    private static @Nullable String findDuckOwner(Throwable thrown) {
        String duck = GameReports.findDuckCastOf(thrown);
        if (duck == null) {
            return null;
        }
        try {
            return Owners.findModOf(Class.forName(duck, false, CrashGuard.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static @Nullable String findModBehind(Throwable thrown) {
        String broke = DataPackFaults.findModOf(thrown, CrashGuard::canLeave);
        if (broke != null) {
            return broke;
        }
        String unapplied = findUnappliedMixinOwner(thrown);
        if (unapplied != null) {
            return unapplied;
        }
        String ducked = findDuckOwner(thrown);
        if (ducked != null) {
            return ducked;
        }
        String merged = findMergedOwner(thrown);
        if (merged != null) {
            return merged;
        }
        List<CallerOwner.Frame> frames = new ArrayList<>();
        ClassLoader game = CrashGuard.class.getClassLoader();
        for (Throwable at : Causes.list(thrown)) {
            if (frames.size() >= FRAMES) {
                break;
            }
            StackTraceElement deeper = null;
            for (StackTraceElement element : findFramesAbove(at)) {
                try {
                    Class<?> type = Class.forName(GameReports.findNamedClass(element.getClassName()), false, game);
                    if (!isRunningOriginal(type, deeper)) {
                        frames.add(new CallerOwner.Frame(type, element.getMethodName()));
                    }
                } catch (ClassNotFoundException | LinkageError e) {
                }
                deeper = element;
            }
        }
        CallerOwner.Owner owner = Owners.findOwnerOf(frames);
        if (owner != null) {
            return owner.mod();
        }
        String left = DataPackFaults.findModFor(CrashGuard::canLeave);
        if (left != null) {
            return left;
        }
        List<String> types = Arrays.stream(Causes.findInnermost(thrown).getStackTrace())
                .map(at -> GameReports.findNamedClass(at.getClassName())).distinct().toList();

        for (CallerOwner.Frame frame : frames) {
            GameReports.LastRebuild last = GameReports.findLastRebuild(frame.type().getName());
            if (last != null && !last.ids().isEmpty() && System.nanoTime() - last.at() < AFTER_SWITCH_NANOS) {
                if (shouldSayBlame(last.at() + " " + frame.type().getName())) {
                    tellBlame(() -> LOGGER.warn("[Hotwire] the game's own code threw within 30 s of {}'s switch,"
                            + " through {}, which that switch redefined, with no mod in the trace: taken as that"
                            + " switch's", last.ids(), frame.type().getName(), thrown));
                }
                return chooseOf(last.ids(), types);
            }
        }
        List<String> recent = lastSwitched;
        if (!recent.isEmpty() && System.nanoTime() - lastSwitchedAt < AFTER_SWITCH_NANOS
                && frames.stream().anyMatch(frame -> GameReports.isRebuilt(frame.type().getName()))) {
            if (shouldSayBlame(String.valueOf(lastSwitchedAt))) {
                tellBlame(() -> LOGGER.warn("[Hotwire] the game's own code threw within 30 s of {}'s switch, through"
                        + " a class a switch redefined and with no mod in the trace: taken as that switch's", recent,
                        thrown));
            }
            return chooseOf(recent, types);
        }
        return null;
    }

    private static String chooseOf(List<String> ids, List<String> types) {
        Guard now = guard;
        return now == null ? ids.getFirst() : chooseOf(ids, types, type -> now.installed().getGraph()
                .findPatchersOf(Set.of(type.replace('.', '/'))));
    }

    static String chooseOf(List<String> ids, List<String> types, Function<String, ? extends Set<String>> patchersOf) {
        for (String type : types) {
            Set<String> patchers = patchersOf.apply(type);
            for (String id : ids) {
                if (patchers.contains(id)) {
                    return id;
                }
            }
        }
        return ids.getFirst();
    }

    private static volatile String saidBlame = "";

    private static void tellBlame(Runnable saying) {
        ActionJournal.CaughtCrash before = ActionJournal.get().findCaughtJustBefore();
        if (before != null && CrashBlame.answerOf(before.decision()) == CrashBlame.Answer.NOT_OURS) {
            Telemetry.runUnsent(saying);
        } else {
            saying.run();
        }
    }

    private static boolean shouldSayBlame(String blame) {
        if (blame.equals(saidBlame)) {
            return false;
        }
        saidBlame = blame;
        return true;
    }

    private static boolean canLeave(@Nullable String mod) {
        return mod != null && Owners.isRecordedMod(mod) && ModPolicy.isSwitchable(mod);
    }

    private static List<StackTraceElement> findFramesAbove(Throwable thrown) {
        return GuardPoints.cut(thrown);
    }

    private static @Nullable String findUnappliedMixinOwner(Throwable thrown) {
        Guard now = guard;
        return now == null ? null : now.unapplied().findOwner(thrown);
    }

    private static @Nullable String findMergedOwner(Throwable thrown) {
        List<Throwable> chain = Causes.list(thrown).reversed();

        for (Throwable at : chain) {
            String mod = findMergedOwnerOf(findFramesAbove(at), Owners::findModOf);
            if (mod != null) {
                return mod.isEmpty() ? null : mod;
            }
        }
        return null;
    }

    static @Nullable String findMergedOwnerOf(List<StackTraceElement> frames,
            Function<Class<?>, @Nullable String> modOf) {
        ClassLoader game = CrashGuard.class.getClassLoader();
        boolean gameInside = false;
        StackTraceElement deeper = null;
        for (StackTraceElement element : frames) {
            StackTraceElement inside = deeper;
            deeper = element;
            Class<?> type;
            try {
                type = Class.forName(element.getClassName(), false, game);
            } catch (ClassNotFoundException | LinkageError e) {
                String mod = element.getClassName().indexOf('/') >= 0
                        ? MergedMembers.findMergedModByName(element.getMethodName()) : null;
                if (Owners.isRecordedMod(mod) && (!gameInside || !isWrapper(element.getMethodName()))) {
                    return mod;
                }
                continue;
            }
            if (isRunningOriginal(type, inside)) {
                continue;
            }
            boolean ofMod = Owners.isRecordedMod(modOf.apply(type));
            Method[] methods;
            try {
                methods = type.getDeclaredMethods();
            } catch (LinkageError | RuntimeException e) {
                if (ofMod) {
                    return "";
                }
                continue;
            }
            boolean merged = false;
            String member = MergedMembers.nameOfMember(element.getMethodName());
            for (Method method : methods) {
                if (method.getName().equals(member)) {
                    String mod = MergedMembers.findMergedMod(method);
                    if (Owners.isRecordedMod(mod)) {
                        if (!gameInside || !isWrapper(element.getMethodName())) {
                            return mod;
                        }
                        merged = true;
                    }
                }
            }
            if (ofMod && !merged) {
                return "";
            }

            gameInside |= !merged && type.getClassLoader() != null && !PLATFORM.equals(type.getClassLoader());
        }
        return null;
    }

    private static boolean isRunningOriginal(Class<?> type, @Nullable StackTraceElement inside) {
        return inside != null && inside.getMethodName().startsWith("mixinextras$bridge$")
                && Owners.isRecordedMod(Owners.findModOf(type));
    }

    private static final ClassLoader PLATFORM = ClassLoader.getPlatformClassLoader();
    private static final Set<String> WRAPPERS = Set.of("wrapOperation", "wrapMethod", "redirect");

    private static boolean isWrapper(String method) {
        int mark = method.indexOf('$');
        return mark > 0 && WRAPPERS.contains(method.substring(0, mark));
    }

    private static final long LEFT_WORLD_NANOS = 60_000_000_000L;

    private static volatile long lastCaughtAt;

    public static boolean onWorldLeft() {
        long caught = lastCaughtAt;
        HotwireEngine engine = EngineApi.findEngine();
        if (engine == null || caught == 0 || System.nanoTime() - caught > LEFT_WORLD_NANOS) {
            return false;
        }
        engine.getScreens().openForLeftWorld();
        return true;
    }

    public static boolean handle(Throwable thrown, CrashPolicy.Site site) {
        Guard current = guard;
        if (current == null) {
            return false;
        }
        GuardPoints.note();
        try {
            boolean goesOn = current.policy().handle(thrown, site);
            if (!goesOn) {
                noteOffer(current, thrown);
            }
            return goesOn;
        } catch (RuntimeException | LinkageError e) {
            thrown.addSuppressed(e);
            LOGGER.warn("[Hotwire] the throw at {} goes back to the game: whose it is could not be told", site, e);
            return false;
        }
    }

    public static List<String> getCaught() {
        Guard made = guard;
        return made == null ? List.of() : List.copyOf(made.caught());
    }
}
