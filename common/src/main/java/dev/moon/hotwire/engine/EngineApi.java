package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.api.ApiStatus;
import dev.moon.hotwire.api.BrokenModPlan;
import dev.moon.hotwire.api.BrokenModSearchRun;
import dev.moon.hotwire.api.ChangePlan;
import dev.moon.hotwire.api.ChangeRequest;
import dev.moon.hotwire.api.HotwireApi;
import dev.moon.hotwire.api.ModLifecycleListener;
import dev.moon.hotwire.api.ModState;
import dev.moon.hotwire.api.ModUpdates;
import dev.moon.hotwire.api.OpeningPrompt;
import dev.moon.hotwire.api.OtherPlayer;
import dev.moon.hotwire.api.PendingTask;
import dev.moon.hotwire.api.Profile;
import dev.moon.hotwire.api.Reason;
import dev.moon.hotwire.api.Registration;
import dev.moon.hotwire.api.SettingGroup;
import dev.moon.hotwire.api.StoreCategory;
import dev.moon.hotwire.api.StoreDownload;
import dev.moon.hotwire.api.StoreKind;
import dev.moon.hotwire.api.StorePackState;
import dev.moon.hotwire.api.StorePage;
import dev.moon.hotwire.api.StoreProject;
import dev.moon.hotwire.api.StoreQuery;
import dev.moon.hotwire.api.SwitchCache;
import dev.moon.hotwire.api.SwitchEntry;
import dev.moon.hotwire.api.SwitchPreview;
import dev.moon.hotwire.api.SwitchProgress;
import dev.moon.hotwire.api.SwitchResult;
import dev.moon.hotwire.api.UrgentHotwire;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.config.ProfileLooks;
import dev.moon.hotwire.config.ProfileStore;
import dev.moon.hotwire.config.SettingsSection;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.plan.SwitchPlan;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.registration.MergedMembers;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.seam.PlayerMods;
import dev.moon.hotwire.seam.SharedMod;
import dev.moon.hotwire.switching.CallerBlocks;
import dev.moon.hotwire.switching.Listeners;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.PlayerMessages;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.switching.SwitchHistory;
import dev.moon.hotwire.switching.Waits;
import dev.moon.hotwire.ui.CacheFill;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.PromptScreen;
import dev.moon.hotwire.ui.list.ModCatalog;
import dev.moon.hotwire.ui.list.ModListModel;
import dev.moon.hotwire.ui.panels.BrokenModRun;
import dev.moon.hotwire.ui.panels.FirstOpenPanel;
import dev.moon.hotwire.update.LiveNames;
import dev.moon.hotwire.update.UrgentUpdate;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class EngineApi implements HotwireApi {
    private static volatile Supplier<@Nullable HotwireEngine> engines = () -> null;

    public static void start(Supplier<@Nullable HotwireEngine> find) {
        engines = find;
    }

    public static @Nullable HotwireEngine findEngine() {
        return engines.get();
    }

    private static volatile boolean startFailed;

    public static void markStartFailed() {
        startFailed = true;
    }

    private static final int REVISION = 7;

    private static volatile boolean onboardingSkipped;

    private static volatile boolean urgentSilenced;

    public static boolean isUrgentSilenced() {
        return urgentSilenced;
    }

    private static volatile @Nullable String keyCardsPlace;

    public static @Nullable String findKeyCardsPlace() {
        return keyCardsPlace;
    }

    public static void finishStart(HotwireEngine engine) {
        if (onboardingSkipped) {
            engine.getSettings().markOnboardingSeen();
        }
    }
    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineApi.class);
    private static final Listeners<Consumer<SwitchResult>> LISTENERS = new Listeners<>();
    private static final Listeners<Runnable> SEARCH_LISTENERS = new Listeners<>();
    private static final Listeners<Runnable> PLAYERS_LISTENERS = new Listeners<>();
    private static final Waits WAITS = new Waits();

    private static final long MODS_FRESH_NANOS = 100_000_000L;

    private final Set<String> prompted = ConcurrentHashMap.newKeySet();
    private final Set<String> unpromptedTold = ConcurrentHashMap.newKeySet();

    @SuppressWarnings("FutureReturnValueIgnored")
    static <T> CompletableFuture<T> onGame(CompletableFuture<T> made) {
        CompletableFuture<T> ended = new CompletableFuture<>();
        made.whenComplete((value, error) -> {
            Runnable end = () -> {
                if (error != null) {
                    ended.completeExceptionally(error);
                } else {
                    ended.complete(value);
                }
            };

            if (Games.isStarted()) {
                Games.getNow().runOnGame(end);
            } else {
                end.run();
            }
        });
        return ended;
    }

    static CompletableFuture<SwitchResult> onGameAsResult(CompletableFuture<SwitchResult> made) {
        return onGame(made.exceptionally(EngineApi::toFailure));
    }

    static SwitchResult toFailure(Throwable error) {
        LOGGER.warn("[Hotwire] a change asked through the API failed", error);
        return new SwitchResult(SwitchResult.Kind.FAILED, List.of(), Lang.get("hotwire.failed", error));
    }

    @Override
    public int getRevision() {
        return REVISION;
    }

    @Override
    public ApiStatus getStatus() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return startFailed ? new ApiStatus(ApiStatus.State.UNAVAILABLE, 0, Lang.get("hotwire.api.start_failed"))
                    : new ApiStatus(ApiStatus.State.STARTING, 0, Lang.get("hotwire.api.starting"));
        }
        if (engine.findParts() == null) {
            return new ApiStatus(ApiStatus.State.UNAVAILABLE, 0, engine.getSwitchRefusal());
        }
        SwitchProgress now = findProgress(engine);
        if (now.running() || engine.tasks.isBusy()) {
            return new ApiStatus(ApiStatus.State.BUSY, now.fraction(), now.step());
        }
        return new ApiStatus(ApiStatus.State.READY, 0, "");
    }

    @Override
    public CompletableFuture<Void> awaitIdle() {
        return onGame(WAITS.awaitTrue(() -> this.getStatus().state() != ApiStatus.State.BUSY));
    }

    @Override
    public List<PendingTask> getPendingTasks() {
        return ApiChanges.findPending();
    }

    @Override
    public boolean cancelPendingTask(String modId) {
        return ApiChanges.cancelPending(modId, null);
    }

    @Override
    public boolean cancelPendingTask(String modId, PendingTask.Kind kind) {
        return ApiChanges.cancelPending(modId, kind);
    }

    @Override
    public boolean revertPendingTask(String modId) {
        return ApiChanges.revertPending(modId);
    }

    @Override
    public boolean cleanUpEarlierVersions(String modId) {
        return ApiChanges.cleanUpEarlier(modId);
    }

    @Override
    public boolean isAddedThisSession(String id) {
        HotwireEngine engine = findEngine();
        return engine != null && engine.isAddedThisSession(id);
    }

    @Override
    public Optional<byte[]> findIcon(String id) {
        return ApiChanges.findIcon(id);
    }

    @Override
    public String findNewerHotwire() {
        HotwireEngine engine = findEngine();
        return engine == null ? "" : engine.findNewerHotwire();
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public CompletableFuture<SwitchResult> updateHotwire() {
        CompletableFuture<SwitchResult> done = new CompletableFuture<>();
        HotwireEngine engine = findEngine();

        String refused = engine == null ? null : ApiConsent.findRefusal(engine, false);
        if (engine == null) {
            done.complete(SwitchResult.ofRefusal(Reason.NOT_READY, Lang.get("hotwire.api.starting")));
        } else if (refused != null) {
            done.complete(SwitchResult.ofRefusal(Reason.REFUSED, refused));
        } else {
            engine.api.changing.incrementAndGet();
            done.whenComplete((result, error) -> engine.api.changing.decrementAndGet());
            Games.getNow().runOnGame(() -> engine.updateHotwireAtNextStart(done));
        }
        return onGameAsResult(done);
    }

    @Override
    public boolean isUpdateCheckOn() {
        HotwireEngine engine = findEngine();
        return engine == null || engine.getSettings().isUpdateCheckOn();
    }

    @Override
    public boolean isLiveUpdateOn() {
        HotwireEngine engine = findEngine();
        return engine == null || engine.getSettings().isLiveUpdateOn();
    }

    @Override
    public void setLiveUpdates(boolean on) {
        HotwireEngine engine = findEngine();
        if (engine != null && engine.getSettings().isLiveUpdateOn() != on) {
            Class<?> caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
            LOGGER.info("[Hotwire] live updates turned {} through the API by {}", on ? "on" : "off",
                    caller.getName());
            engine.getSettings().setLiveUpdates(on);

            if (!on) {
                String mod = TripwireSites.findModOfClass(caller.getName().replace('.', '/'));
                String name = mod == null ? caller.getSimpleName() : FabricLoader.getInstance().getModContainer(mod)
                        .map(found -> found.getMetadata().getName()).orElse(mod);
                engine.showMessage(Lang.get("hotwire.api.live_updates_off", name), true);
            }
        }
    }

    @Override
    public CompletableFuture<ModUpdates> checkUpdates() {
        return onGame(ApiChanges.checkUpdates());
    }

    @Override
    public CompletableFuture<ChangePlan> planChange(ChangeRequest request) {
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        return onGame(ApiChanges.plan(request, callers));
    }

    @Override
    public SwitchProgress getProgress() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return new SwitchProgress(false, 0, "", 0, 0, "");
        }
        return findProgress(engine);
    }

    private static SwitchProgress findProgress(HotwireEngine engine) {
        Progress.Snapshot now = engine.getProgress().snapshot();
        if (now.running()) {
            return new SwitchProgress(true, now.getFraction(), now.describe(), now.countDone(), now.countTotal(),
                    now.subject());
        }
        if (engine.api.switching.get() > 0 || engine.api.changing.get() > 0) {
            boolean after = now.run() > engine.api.runAtStart;
            return new SwitchProgress(true, after ? now.getFraction() : 0, Lang.get(after
                    ? "hotwire.progress.finishing" : "hotwire.progress.preparing"), 0, 0, after ? now.subject() : "");
        }
        return new SwitchProgress(false, 0, "", 0, 0, "");
    }

    @Override
    public List<ModState> getMods() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return List.of();
        }
        CallerBlocks.Callers callers = findCallers();
        ApiState.ModRowCache seen = engine.api.rowsSeen.get(callers);
        long now = System.nanoTime();

        long calls = LifecycleListeners.countCalls();
        if (seen == null || now - seen.at() > MODS_FRESH_NANOS || seen.calls() != calls) {
            seen = new ApiState.ModRowCache(now, calls, makeRows(engine, callers));
            engine.api.rowsSeen.put(callers, seen);
        }
        return seen.mods();
    }

    private static List<ModState> makeRows(HotwireEngine engine, CallerBlocks.Callers callers) {
        Map<String, String> neededBy = new HashMap<>();
        for (String caller : callers.mods()) {
            for (String needed : engine.getGraph().getUses(caller)) {
                neededBy.putIfAbsent(needed, caller);
            }
        }
        List<ModState> rows = new ArrayList<>(engine.getMods().stream().map(mod -> makeRow(engine, mod.id(), mod.name(),
                mod.version(), mod.on(), CallerBlocks.describeRow(mod.id(), ModPolicy.isSwitchable(mod.id()), callers,
                        neededBy, engine::nameOfMod), engine.findCopyOf(mod.id()))).toList());

        Set<String> listed = new HashSet<>();
        rows.forEach(row -> listed.add(row.id()));
        for (String id : LifecycleListeners.findStarting()) {
            if (!listed.add(id)) {
                continue;
            }
            FabricLoader.getInstance().getModContainer(id).ifPresent(mod -> rows.add(makeRow(engine, id,
                    mod.getMetadata().getName(), mod.getMetadata().getVersion().getFriendlyString(), true,
                    Lang.get("hotwire.api.starting"), engine.findCopyOf(id))));
        }

        ModGraph graph = engine.getGraph();
        engine.getCopies().forEach((id, of) -> {
            if (!listed.contains(id) && FabricLoader.getInstance().isModLoaded(id) && listed.add(id)) {
                FabricLoader.getInstance().getModContainer(id).ifPresent(mod -> rows.add(makeRow(engine, id,
                        mod.getMetadata().getName(), mod.getMetadata().getVersion().getFriendlyString(), true,
                        Lang.get("hotwire.api.nested_row", graph.getContainers(id).stream()
                                .findFirst().map(engine::nameOfMod).orElseGet(() -> Lang.get("hotwire.api.a_mod"))),
                        of)));
            }
        });

        for (String id : graph.getIds()) {
            String carrier = findCarrier(graph, id);

            Map<String, String> copies = engine.getCopies();
            if (carrier == null || LiveNames.findCopiesOf(id).stream().anyMatch(copies::containsKey)
                    || !listed.add(id)) {
                continue;
            }
            graph.find(id).ifPresent(manifest -> rows.add(makeRow(engine, id, manifest.name(), manifest.version(),
                    engine.isOn(id), Lang.get("hotwire.api.nested_row", engine.nameOfMod(carrier)),
                    engine.findCopyOf(id))));
        }
        return List.copyOf(rows);
    }

    private static ModState makeRow(HotwireEngine engine, String id, String name, String version, boolean on,
            String blocked, @Nullable String copyOf) {
        return new ModState(id, name, version, on, engine.getDisabled().isDisabledSinceStart(id), blocked.isEmpty(),
                blocked, copyOf, engine.getCatalog().isLibrary(id), isCrashedOff(id), findAuthors(engine, id),
                findCarrier(engine.getGraph(), id));
    }

    static @Nullable String findCarrier(ModGraph graph, String id) {
        SortedSet<String> containers = graph.getContainers(id);
        return containers.isEmpty() || graph.isInstalledOnItsOwn(id) ? null : containers.first();
    }

    @Override
    public List<SwitchEntry> findHistory(String modId) {
        return SwitchHistory.get().find(modId).stream().map(entry -> toEntry(modId, entry)).toList();
    }

    @Override
    public List<SwitchEntry> getHistory() {
        return SwitchHistory.get().findAll().stream().map(one -> toEntry(one.getKey(), one.getValue())).toList();
    }

    private static SwitchEntry toEntry(String id, SwitchHistory.Entry entry) {
        return new SwitchEntry(id, entry.off(), entry.atMillis(), SwitchEntry.Cause.valueOf(entry.cause().name()),
                entry.by());
    }

    private static boolean isCrashedOff(String id) {
        return SwitchHistory.get().isCrashedOffSince(id, ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    private static List<String> findAuthors(HotwireEngine engine, String id) {
        return engine.getGraph().find(id).map(ModManifest::authors).orElse(List.of());
    }

    @Override
    public Optional<ModState> findMod(String modId) {
        return this.getMods().stream().filter(mod -> mod.id().equals(modId)).findFirst();
    }

    @Override
    public SwitchPreview previewOff(Collection<String> ids) {
        return preview(true, List.copyOf(ids), findCallers());
    }

    @Override
    public SwitchPreview previewOn(Collection<String> ids) {
        return preview(false, List.copyOf(ids), findCallers());
    }

    @Override
    public CompletableFuture<SwitchResult> turnOff(Collection<String> ids) {
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        return switchFor(true, List.copyOf(ids), callers, false);
    }

    @Override
    public CompletableFuture<SwitchResult> turnOn(Collection<String> ids) {
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        return switchFor(false, List.copyOf(ids), callers, false);
    }

    @Override
    public boolean showPrompt() {
        AheadWork.ask();
        String asker = findCallers().findAsker();
        if (asker != null) {
            this.prompted.add(asker);
        }
        HotwireEngine engine = findEngine();
        if (engine == null || engine.isFirstOpenAccepted()) {
            return false;
        }
        Games.getNow().runOnGame(() -> openPrompt(engine));
        return true;
    }

    @Override
    public void skipOnboarding() {
        onboardingSkipped = true;
        HotwireEngine engine = findEngine();
        LOGGER.info("[Hotwire] {} asked that Hotwire's first-time screens are not shown{}",
                Objects.requireNonNullElse(findCallers().findAsker(), "a mod"),
                engine == null ? "; marked as Hotwire starts" : "");
        if (engine != null) {
            engine.getSettings().markOnboardingSeen();
        }
    }

    @Override
    public boolean isOnboardingSeen() {
        HotwireEngine engine = findEngine();
        return engine == null ? onboardingSkipped : engine.getSettings().isChoicesMade();
    }

    @Override
    public @Nullable UrgentHotwire findUrgentHotwire() {
        HotwireEngine engine = findEngine();
        UrgentUpdate urgent = engine == null ? null : engine.units.findUrgent();
        return urgent == null ? null : new UrgentHotwire(urgent.version(), urgent.message());
    }

    @Override
    public void pointKeyCardsHere() {
        String asker = findCallers().findAsker();
        if (asker != null && keyCardsPlace == null) {
            keyCardsPlace = asker;
            LOGGER.info("[Hotwire] {} asked that the cards about Hotwire's key name it as a way in", asker);
        }
    }

    @Override
    public void hideUrgentNotice() {
        if (!urgentSilenced) {
            urgentSilenced = true;
            LOGGER.info("[Hotwire] {} tells the player of an urgent Hotwire itself; Hotwire's own notice stays silent",
                    Objects.requireNonNullElse(findCallers().findAsker(), "a mod"));
        }
    }

    @Override
    public @Nullable OpeningPrompt findOpeningPrompt() {
        AheadWork.ask();
        String asker = findCallers().findAsker();
        if (asker != null) {
            this.prompted.add(asker);
        }
        HotwireEngine engine = findEngine();
        if (engine == null || engine.isFirstOpenAccepted()) {
            return null;
        }
        return new OpeningPrompt() {
            @Override
            public String getTitle() {
                return Lang.get("hotwire.first_open.title");
            }

            @Override
            public List<String> getLines() {
                return List.of(Lang.get("hotwire.first_open.what"), Lang.get("hotwire.first_open.work"),
                        Lang.get("hotwire.first_open.report"), Lang.get("hotwire.first_open.crash"));
            }

            @Override
            public String getAcceptText() {
                return Lang.get("hotwire.first_open.accept");
            }

            @Override
            public String getOpenHotwireText() {
                return Lang.get("hotwire.first_open.open_hotwire");
            }

            @Override
            public int getWaitSeconds() {
                return (int) FirstOpenPanel.WAIT;
            }

            @Override
            public void accept() {
                Games.getNow().runOnGame(engine::acceptFirstOpen);
            }

            @Override
            public void acceptAndOpenHotwire() {
                this.accept();
                Games.getNow().runOnGame(engine::open);
            }
        };
    }

    @Override
    public @Nullable OpeningPrompt findDownloadsWarning() {
        HotwireEngine engine = findEngine();
        if (engine == null || engine.isDownloadsWarned()) {
            return null;
        }
        return new OpeningPrompt() {
            @Override
            public String getTitle() {
                return Lang.get("hotwire.downloads_warning.title");
            }

            @Override
            public List<String> getLines() {
                return List.of(Lang.get("hotwire.downloads_warning.api"), Lang.get("hotwire.downloads_warning.source"),
                        Lang.get("hotwire.downloads_warning.mind"), Lang.get("hotwire.downloads_warning.host"));
            }

            @Override
            public String getAcceptText() {
                return Lang.get("hotwire.first_open.accept");
            }

            @Override
            public String getOpenHotwireText() {
                return Lang.get("hotwire.first_open.open_hotwire");
            }

            @Override
            public int getWaitSeconds() {
                return (int) FirstOpenPanel.WAIT;
            }

            @Override
            public void accept() {
                Games.getNow().runOnGame(engine::markDownloadsWarned);
            }

            @Override
            public void acceptAndOpenHotwire() {
                this.accept();
                Games.getNow().runOnGame(engine::open);
            }
        };
    }

    @Override
    public String findOwnName(Class<?> type) {
        return Objects.requireNonNull(LiveNames.findOwnName(type.getName()));
    }

    @Override
    public Optional<Class<?>> findRunningClass(String ownName) {
        try {
            return Optional.of(LiveNames.findRunning(ownName, EngineApi.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return Optional.empty();
        }
    }

    @Override
    public CompletableFuture<StorePage> searchStore(StoreQuery query) {
        return onGame(StoreApi.search(query));
    }

    @Override
    public List<StoreCategory> getStoreCategories(StoreKind kind) {
        return StoreApi.getCategories(kind);
    }

    @Override
    public CompletableFuture<List<String>> findStoreGameVersions() {
        return onGame(StoreApi.findGameVersions());
    }

    @Override
    public CompletableFuture<Optional<StoreProject>> findStoreProject(StoreQuery browsing, String idOrSlug) {
        return onGame(StoreApi.findProject(browsing, idOrSlug));
    }

    @Override
    public CompletableFuture<SwitchResult> queueForNextStart(String idOrSlug, String versionId) {
        return onGameAsResult(StoreApi.queueForNextStart(idOrSlug, versionId));
    }

    @Override
    public CompletableFuture<SwitchResult> saveToDownloads(StoreQuery browsing, String idOrSlug, String versionId) {
        return onGameAsResult(StoreApi.saveToDownloads(browsing, idOrSlug, versionId));
    }

    @Override
    public void openDownloads() {
        StoreApi.openDownloads();
    }

    @Override
    public CompletableFuture<SwitchResult> fetchPack(StoreKind kind, String idOrSlug, String versionId) {
        HotwireEngine engine = findEngine();
        String refused = engine == null ? Lang.get("hotwire.api.starting") : ApiConsent.findRefusal(engine, true);
        if (refused != null) {
            return onGameAsResult(CompletableFuture.completedFuture(SwitchResult.ofRefusal(engine == null
                    ? Reason.NOT_READY : Reason.REFUSED, refused)));
        }
        return onGameAsResult(StoreApi.fetchPack(kind, idOrSlug, versionId, WAITS));
    }

    @Override
    public StorePackState findPackState(StoreKind kind, String idOrSlug) {
        return StoreApi.findPackState(kind, idOrSlug);
    }

    @Override
    public CompletableFuture<SwitchResult> togglePack(StoreKind kind, String idOrSlug) {
        return onGameAsResult(StoreApi.togglePack(kind, idOrSlug, WAITS));
    }

    @Override
    public CompletableFuture<SwitchResult> addPack(StoreKind kind, Path file) {
        SwitchResult refused = findChangeRefusal();
        return onGameAsResult(refused != null ? CompletableFuture.completedFuture(refused)
                : StoreApi.addPack(kind, file));
    }

    @Override
    public CompletableFuture<SwitchResult> deleteMod(String modId) {
        String asker = findCallers().findAsker();
        SwitchResult refused = findChangeRefusal();
        HotwireEngine engine = findEngine();
        if (refused == null) {
            refused = ApiConsent.findSearching();
        }
        if (engine == null || refused != null) {
            return onGameAsResult(CompletableFuture.completedFuture(refused));
        }
        LOGGER.info("[Hotwire] {} asked to delete {}", Objects.requireNonNullElse(asker, "a mod"), modId);
        return onGameAsResult(engine.delete(modId));
    }

    private static @Nullable SwitchResult findChangeRefusal() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return SwitchResult.ofRefusal(Reason.NOT_READY, Lang.get("hotwire.api.starting"));
        }
        String refused = ApiConsent.findRefusal(engine, false);
        return refused == null ? null : SwitchResult.ofRefusal(Reason.REFUSED, refused);
    }

    @Override
    public List<StoreDownload> getStoreDownloads() {
        return StoreApi.getDownloads();
    }

    @Override
    public boolean pauseDownload(int id) {
        return Downloads.pause(id);
    }

    @Override
    public boolean resumeDownload(int id) {
        return Downloads.resume(id);
    }

    @Override
    public boolean stopDownload(int id) {
        return Downloads.stop(id);
    }

    @Override
    public void openScreen() {
        HotwireEngine engine = findEngine();
        if (engine != null) {
            Games.getNow().runOnGame(engine::open);
        }
    }

    private static void openPrompt(HotwireEngine engine) {
        Object back = engine.units.findOpenScreen();
        Games.getNow().showScreen(engine.units.wrapPrompt(new PromptScreen(() -> {
            engine.acceptFirstOpen();
            Games.getNow().showScreen(back);
        }, () -> {
            engine.acceptFirstOpen();
            Games.getNow().showScreen(engine.getScreens().makeScreen(back));
        })));
    }

    private void tellIfUnprompted(CallerBlocks.Callers callers) {
        String asker = callers.findAsker();
        HotwireEngine engine = findEngine();
        if (asker == null || engine == null || this.prompted.contains(asker) || !this.unpromptedTold.add(asker)) {
            return;
        }
        LOGGER.warn("[Hotwire] {} switched mods without showing the opening prompt (HotwireApi.showPrompt)", asker);
        engine.units.showChat(Lang.get("hotwire.api.no_prompt", engine.nameOfMod(asker)), true, "");
    }

    private static CallerBlocks.Callers findCallers() {
        List<StackWalker.StackFrame> frames = STACK.walk(Stream::toList);
        List<String> mods = new ArrayList<>();
        boolean hotwire = false;
        for (StackWalker.StackFrame frame : frames) {
            if (frame.getDeclaringClass() == EngineApi.class) {
                continue;
            }
            String mod = findModOf(frame);
            if (mod != null && ModPolicy.isHotwire(mod)) {
                hotwire = true;
            } else if (mod != null && Owners.isRecordedMod(mod)) {
                mods.add(mod);
            } else if (!mods.isEmpty() && GameNames.isGame(frame.getClassName())) {
                mods.add(GameNames.MINECRAFT);
            }
        }
        HotwireEngine engine = findEngine();
        List<String> askers = engine == null ? mods.stream().limit(1).toList()
                : CallerBlocks.findAskers(mods, (user, used) -> engine.getGraph().getUses(user).contains(used));
        return new CallerBlocks.Callers(askers, hotwire || !mods.isEmpty());
    }

    private static @Nullable String findModOf(StackWalker.StackFrame frame) {
        Class<?> type = frame.getDeclaringClass();
        String merged = frame.getMethodName().indexOf('$') < 0 ? null : findMergedModOf(type, frame);
        return merged != null ? merged : Owners.findModOrShipper(type);
    }

    private static @Nullable String findMergedModOf(Class<?> type, StackWalker.StackFrame frame) {
        String internal = Type.getInternalName(type);
        if (HandlerGuards.isWritten(internal) && HandlerGuards.getPresentMixins(internal).isEmpty()) {
            return MergedMembers.findMergedModByName(frame.getMethodName());
        }
        try {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(frame.getMethodName())
                        && Arrays.equals(method.getParameterTypes(), frame.getMethodType().parameterArray())) {
                    String merged = MergedMembers.findMergedMod(method);
                    if (merged != null) {
                        return merged;
                    }
                }
            }
        } catch (LinkageError e) {
        }
        return null;
    }

    @Override
    public Registration addListener(Consumer<SwitchResult> listener) {
        return LISTENERS.add(listener, Owners.findModOrShipper(listener.getClass()));
    }

    @Override
    public Registration addLifecycleListener(ModLifecycleListener listener) {
        return LifecycleListeners.add(listener);
    }

    @Override
    public Registration addLifecycleListener(String modId, ModLifecycleListener listener) {
        return LifecycleListeners.add(modId, listener);
    }

    @Override
    public CompletableFuture<Path> writeReport(String why) {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return CompletableFuture.failedFuture(new IllegalStateException(Lang.get("hotwire.api.starting")));
        }
        String asker = findCallers().findAsker();
        String name = asker == null ? Lang.get("hotwire.api.a_mod") : engine.nameOfMod(asker);
        return onGame(engine.getScreens().writeReportZip(Lang.get("hotwire.report.file.mod_asked", name), name
                + " asked for a report: "
                + why));
    }

    static CompletableFuture<SwitchResult> beginSwitch(HotwireEngine engine) {
        engine.api.switching.incrementAndGet();
        engine.api.runAtStart = engine.getProgress().snapshot().run();
        return new CompletableFuture<>();
    }

    static void endSwitch(HotwireEngine engine, CompletableFuture<SwitchResult> ended, SwitchResult result) {
        engine.api.switching.decrementAndGet();
        engine.api.rowsSeen.clear();
        ended.complete(result);
        LISTENERS.tell("a switch's end", engine::isOn, listener -> listener.accept(result));
    }

    static void tellSwitched(SwitchResult result) {
        HotwireEngine engine = findEngine();
        if (engine != null) {
            engine.api.rowsSeen.clear();
            LISTENERS.tell("a switch's end", engine::isOn, listener -> listener.accept(result));
        }
    }

    static void endIfFailed(HotwireEngine engine, CompletableFuture<SwitchResult> ended, @Nullable Throwable error,
            boolean off, List<String> ids) {
        if (error != null && !ended.isDone()) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            Games.getNow().runOnGame(() -> {
                endSwitch(engine, ended, new SwitchResult(SwitchResult.Kind.FAILED, List.of(),
                        Lang.get("hotwire.failed", error)));
                BrokenModRun.noteThrew(off, ids, Objects.requireNonNullElseGet(cause.getMessage(), cause::toString));
                engine.refreshScreen();
            });
        }
    }

    static SwitchResult toResult(ModSwitcher.Result result, String said, List<?> faults) {
        return switch (result) {
            case ModSwitcher.Result.Done done when !faults.isEmpty() -> new SwitchResult(SwitchResult.Kind.DONE,
                    done.plan().order(), said).withReason(Reason.FAULTS);
            case ModSwitcher.Result.Done done -> new SwitchResult(SwitchResult.Kind.DONE, done.plan().order(), said);
            case ModSwitcher.Result.Refused refused -> new SwitchResult(SwitchResult.Kind.REFUSED, List.of(), said);

            case ModSwitcher.Result.Failed failed when failed.cause().isRestartOnly() ->
                    SwitchResult.ofRefusal(Reason.NEEDS_RESTART, said);
            case ModSwitcher.Result.Failed failed -> new SwitchResult(failed.cause().reopenFixes()
                    ? SwitchResult.Kind.NEEDS_REOPEN : SwitchResult.Kind.FAILED, List.of(), said);
        };
    }

    static SwitchResult toResult(ModAdder.Result result) {
        return switch (result) {
            case ModAdder.Result.Added added -> new SwitchResult(SwitchResult.Kind.DONE, added.ids(), "");
            case ModAdder.Result.Queued queued -> new SwitchResult(SwitchResult.Kind.DONE, List.of(),
                    queued.message());

            case ModAdder.Result.Refused refused when refused.reopens() -> new SwitchResult(
                    SwitchResult.Kind.NEEDS_REOPEN, List.of(), refused.reason());
            case ModAdder.Result.Refused refused when refused.restartOnly() -> SwitchResult.ofRefusal(
                    Reason.NEEDS_RESTART, refused.reason());
            case ModAdder.Result.Refused refused -> new SwitchResult(SwitchResult.Kind.REFUSED, List.of(),
                    refused.reason());
            case ModAdder.Result.Failed failed -> new SwitchResult(ModAdder.isWorldBuilt(failed)
                    ? SwitchResult.Kind.NEEDS_REOPEN : SwitchResult.Kind.FAILED, List.of(), failed.reason());
        };
    }

    static SwitchPreview preview(boolean off, List<String> ids, CallerBlocks.Callers callers) {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return new SwitchPreview(false, Reason.NOT_READY, List.of(), Lang.get("hotwire.api.starting"));
        }
        JvmParts parts = engine.findParts();
        if (parts == null) {
            return new SwitchPreview(false, Reason.NOT_READY, List.of(), engine.getSwitchRefusal());
        }
        if (engine.isWorldLocked()) {
            return new SwitchPreview(false, Reason.WORLD_LOCKED, List.of(), Lang.get("hotwire.switch.world_locked"));
        }
        SwitchResult searching = ApiConsent.findSearching();
        if (searching != null) {
            return new SwitchPreview(false, searching.reason(), List.of(), searching.message());
        }
        ModSwitcher switcher = parts.runner().getSwitcher();

        List<String> back = off ? List.of() : ids.stream().filter(engine.getDisabled()::isDisabledSinceStart).toList();
        List<String> rest = ids.stream().filter(id -> !back.contains(id)).toList();
        SwitchPlan plan = off ? switcher.planOffWhole(ids) : switcher.planOn(rest);
        if (plan.isRefused()) {
            return new SwitchPreview(false, Reason.REFUSED, List.of(), PlayerMessages.describe(
                    new ModSwitcher.Result.Refused(plan), engine::nameOfMod));
        }
        String self = CallerBlocks.findRefusal(plan, ids, callers, engine::nameOfMod);
        if (self != null) {
            return new SwitchPreview(false, Reason.REFUSED, List.of(), self);
        }

        if (off && !plan.order().isEmpty() && parts.runner().hasWorldContent(plan.order())
                && !parts.runner().hasLeavingContent(plan.order())) {
            return new SwitchPreview(false, Reason.NEEDS_RESTART, List.of(), Lang.get(
                    "hotwire.api.preview_next_start_off", PlayerMessages.joinNames(plan.order(), engine::nameOfMod)));
        }
        if (plan.order().isEmpty() && back.isEmpty()) {
            return new SwitchPreview(true, Reason.NONE, List.of(), Lang.get(off ? "hotwire.switch.already_off"
                    : "hotwire.switch.already_on"));
        }
        List<String> all = new ArrayList<>(back);
        all.addAll(plan.order());
        String said = back.isEmpty() ? "" : Lang.get("hotwire.api.back_from_jar",
                PlayerMessages.joinNames(back, engine::nameOfMod)) + " ";
        return new SwitchPreview(true, Reason.NONE, List.copyOf(all), (said + (plan.order().isEmpty() ? ""
                : Lang.get(off ? "hotwire.switch.preview_off" : "hotwire.switch.preview_on",
                        PlayerMessages.joinNames(plan.order(), engine::nameOfMod)))).strip());
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static CompletableFuture<SwitchResult> switchFor(boolean off, List<String> asked,
            CallerBlocks.Callers callers, boolean byPlayer) {
        CompletableFuture<SwitchResult> ended = new CompletableFuture<>();
        Games.getNow().runOnGame(() -> {
            try {
                HotwireEngine engine = findEngine();
                JvmParts parts = engine == null ? null : engine.findParts();
                if (engine == null || parts == null) {
                    ended.complete(SwitchResult.ofRefusal(Reason.NOT_READY, engine == null
                            ? Lang.get("hotwire.api.starting") : engine.getSwitchRefusal()));
                    return;
                }
                String refused = ApiConsent.findRefusal(engine, false);
                if (refused != null) {
                    ended.complete(SwitchResult.ofRefusal(Reason.REFUSED, refused));
                    return;
                }
                SwitchResult searching = ApiConsent.findSearching();
                if (searching != null) {
                    ended.complete(searching);
                    return;
                }
                String self = off ? CallerBlocks.findRefusal(parts.runner().getSwitcher().planOff(asked), asked,
                        callers, engine::nameOfMod) : null;
                if (self != null) {
                    ended.complete(SwitchResult.ofRefusal(Reason.REFUSED, self));
                    return;
                }
                boolean locked = engine.isWorldLocked();
                engine.switchFor(off, asked).whenComplete((result, error) -> {
                    if (error == null && result.isDone()) {
                        engine.noteAsked(result.switched(), off, findCause(byPlayer),
                                nameAsker(engine, callers, byPlayer));
                    }
                    ended.complete(error != null
                            ? toFailure(error) : locked && result.kind() == SwitchResult.Kind.REFUSED
                                    ? result.withReason(Reason.WORLD_LOCKED) : result);
                });
            } catch (RuntimeException | LinkageError e) {
                ended.complete(toFailure(e));
            }
        });
        return ended;
    }

    static SwitchHistory.Cause findCause(boolean byPlayer) {
        return byPlayer ? SwitchHistory.Cause.PLAYER : SwitchHistory.Cause.MOD;
    }

    static String nameAsker(HotwireEngine engine, CallerBlocks.Callers callers, boolean byPlayer) {
        String asker = byPlayer ? null : callers.findAsker();
        return asker == null ? "" : engine.nameOfMod(asker);
    }

    @Override
    public Optional<SwitchCache> getSwitchCache() {
        HotwireEngine engine = findEngine();
        CacheFill fill = engine == null ? null : engine.getCaches().getCacheFill();
        return fill == null ? Optional.empty() : Optional.of(new SwitchCache(fill.done(), fill.of(), fill.running(),
                fill.savedBytes(), fill.estimatedBytes(), fill.millisLeft(), fill.folderBytes(), fill.limitBytes(),
                fill.outdated()));
    }

    @Override
    public boolean fillSwitchCache(boolean go) {
        HotwireEngine engine = findConsented();
        if (engine == null || engine.getCaches().getCacheFill() == null) {
            return false;
        }
        engine.getCaches().fillCache(go);
        return true;
    }

    @Override
    public boolean clearSwitchCache() {
        HotwireEngine engine = findConsented();
        if (engine == null || engine.getCaches().getCacheFill() == null) {
            return false;
        }
        engine.getCaches().clearCache(String.valueOf(CacheLimit.findCacheFolder().getFileName()));
        return true;
    }

    @Override
    public boolean setSwitchCacheLimit(long bytes) {
        HotwireEngine engine = findConsented();
        if (engine == null || engine.getCaches().getCacheFill() == null) {
            return false;
        }
        engine.getCaches().setCacheLimit((int) Math.max(0, Math.min(Integer.MAX_VALUE, bytes >> 20)));
        return true;
    }

    private static @Nullable HotwireEngine findConsented() {
        HotwireEngine engine = findEngine();
        return engine == null || ApiConsent.findRefusal(engine, false) != null ? null : engine;
    }

    @Override
    public List<OtherPlayer> getPlayers() {
        HotwireEngine engine = findEngine();
        return engine == null ? List.of() : engine.findPlayers().stream().map(player -> new OtherPlayer(player.player(),
                player.name(), player.sharing(), player.mods().stream().map(mod -> new OtherPlayer.Mod(mod.mod(),
                        mod.on(), mod.version(), mod.project())).toList())).toList();
    }

    @Override
    public Registration addPlayersListener(Runnable listener) {
        return PLAYERS_LISTENERS.add(listener, Owners.findModOrShipper(listener.getClass()));
    }

    static void tellPlayersChanged() {
        HotwireEngine engine = findEngine();
        if (engine != null) {
            Games.getNow().runOnGame(() -> PLAYERS_LISTENERS.tell("the players' mods", engine::isOn, Runnable::run));
        }
    }

    @Override
    public boolean isSharingMods() {
        HotwireEngine engine = findEngine();
        return engine != null && engine.isSharingMods();
    }

    @Override
    public boolean setSharingMods(boolean share) {
        HotwireEngine engine = findConsented();
        if (engine == null) {
            return false;
        }
        if (engine.isSharingMods() != share) {
            LOGGER.info("[Hotwire] sharing this game's mods turned {} through the API by {}", share ? "on" : "off",
                    Objects.requireNonNullElse(findCallers().findAsker(), "a mod"));
            engine.setSharingMods(share);
        }
        return true;
    }

    @Override
    public CompletableFuture<ChangePlan> planMatchPlayer(UUID player) {
        HotwireEngine engine = findEngine();
        List<SharedMod> theirs = engine == null ? List.of() : engine.findPlayers().stream()
                .filter(one -> one.player().equals(player)).findFirst().map(PlayerMods::mods).orElse(List.of());
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        List<String> adds = new ArrayList<>();
        ChangeRequest request = engine == null ? new ChangeRequest() : engine.findMatchRequest(theirs, adds);
        return onGame(ApiChanges.plan(request, callers, adds));
    }

    @Override
    public List<String> findDependents(String modId) {
        HotwireEngine engine = findEngine();
        ModCatalog catalog = engine == null ? null : engine.getCatalog();
        return catalog == null || !catalog.isOn(modId) ? List.of()
                : List.copyOf(new ModListModel(catalog).getDependentsOf(modId));
    }

    @Override
    public List<Profile> getProfiles() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return List.of();
        }
        ProfileStore store = engine.profiles;
        String active = store.getCurrent();
        return store.getNames().stream().map(name -> new Profile(name, List.copyOf(store.getModsIn(name)),
                store.getServersOf(name), store.getLooks().isPacks(name), store.getLooks().isShaders(name),
                name.equals(active))).toList();
    }

    @Override
    public @Nullable String findCurrentProfile() {
        HotwireEngine engine = findEngine();
        if (engine == null) {
            return null;
        }
        String noted = engine.profiles.getCurrent();
        if (noted != null && engine.planProfile(noted).isEmpty()) {
            return noted;
        }
        return engine.profiles.getNames().stream().filter(name -> engine.planProfile(name).isEmpty()).findFirst()
                .orElse(null);
    }

    @Override
    public CompletableFuture<ChangePlan> planProfile(String name) {
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        HotwireEngine engine = findEngine();
        if (engine != null && !engine.profiles.getNames().contains(name)) {
            return onGame(CompletableFuture.completedFuture(ApiChanges.refuse(Lang.get("hotwire.api.no_profile",
                    name), callers)));
        }
        ProfileStore.ProfilePlan plan = engine == null ? null : engine.planProfile(name);
        ChangeRequest request = plan == null ? new ChangeRequest()
                : new ChangeRequest().off(plan.turnOff()).on(plan.turnOn());
        return onGame(ApiChanges.plan(request, callers).thenCompose(made -> supplyOnGame(() ->
                new ProfileChange(made, name, made.canApply() ? describeLooks(findEngine(), name) : List.of()))));
    }

    private static List<String> describeLooks(@Nullable HotwireEngine engine, String name) {
        if (engine == null || name.equals(engine.profiles.getCurrent())) {
            return List.of();
        }
        ProfileLooks.Changing changing = engine.profiles.getLooks().findChanging(name);
        List<String> said = new ArrayList<>();
        if (changing.packs()) {
            said.add(Lang.get("hotwire.api.profile_packs"));
        }
        if (changing.shader()) {
            said.add(Lang.get("hotwire.api.profile_shader"));
        }
        return said;
    }

    @Override
    public CompletableFuture<String> saveProfile(String name) {
        return changeProfile(name, false, (engine, store) -> {
            if (ProfileStore.clean(name).isEmpty()) {
                return Lang.get("hotwire.api.profile_needs_name");
            }
            Set<String> on = new LinkedHashSet<>();
            engine.findProfileMods().stream().filter(engine::isOn).forEach(on::add);
            return store.save(name, on) ? "" : Lang.get("hotwire.setup.name_taken", ProfileStore.clean(name));
        });
    }

    @Override
    public CompletableFuture<String> renameProfile(String from, String to) {
        return changeProfile(from, true, (engine, store) -> ProfileStore.clean(to).isEmpty()
                ? Lang.get("hotwire.api.profile_needs_name")
                : store.rename(from, to) ? "" : Lang.get("hotwire.setup.name_taken", to));
    }

    @Override
    public CompletableFuture<String> deleteProfile(String name) {
        return changeProfile(name, true, (engine, store) -> {
            store.delete(name);
            return "";
        });
    }

    @Override
    public CompletableFuture<String> addProfileServer(String name, String address) {
        return changeProfile(name, true, (engine, store) -> store.addServer(name, address) ? ""
                : Lang.get("hotwire.profiles.bad_address"));
    }

    @Override
    public CompletableFuture<String> removeProfileServer(String name, String address) {
        return changeProfile(name, true, (engine, store) -> {
            store.removeServer(name, address);
            return "";
        });
    }

    @Override
    public CompletableFuture<String> setProfileLooks(String name, boolean packs, boolean shader) {
        return changeProfile(name, true, (engine, store) -> {
            store.getLooks().set(name, packs, shader);
            return "";
        });
    }

    @Override
    public CompletableFuture<String> setProfileMod(String name, String modId, boolean on) {
        return changeProfile(name, true, (engine, store) -> {
            if (on && engine.getMods().stream().noneMatch(mod -> mod.id().equals(modId))) {
                return Lang.get("hotwire.switch.not_installed", engine.nameOfMod(modId));
            }
            store.setMod(name, modId, on);
            return "";
        });
    }

    @Override
    public List<SettingGroup> getSettings() {
        HotwireEngine engine = findEngine();
        return engine == null ? List.of() : engine.getSettingsSections().stream().filter(SettingsSection::enabled)
                .map(section -> new SettingGroup(section.title(), section.note(), section.options().stream()
                        .map(option -> new SettingGroup.Setting(option.id(), option.label(), option.choices().stream()
                                .map(one -> new SettingGroup.Choice(one.label(), one.explains())).toList(),
                                option.chosen())).toList())).toList();
    }

    @Override
    public boolean chooseSetting(String id, int choice) {
        HotwireEngine engine = findConsented();
        boolean listed = this.getSettings().stream().flatMap(group -> group.settings().stream())
                .anyMatch(setting -> setting.id().equals(id) && choice >= 0 && choice < setting.choices().size());
        if (engine == null || !listed) {
            return false;
        }
        Games.getNow().runOnGame(() -> engine.chooseSetting(id, choice));
        return true;
    }

    @Override
    public CompletableFuture<BrokenModPlan> planBrokenModSearch(Collection<String> keepOn) {
        List<String> kept = List.copyOf(keepOn);
        List<String> askers = findCallers().mods();
        return supplyOnGame(() -> {
            HotwireEngine engine = findEngine();
            return engine == null ? new BrokenModPlan(List.of(), List.of(), 0)
                    : BrokenModRun.plan(engine, kept, askers);
        });
    }

    @Override
    public CompletableFuture<String> startBrokenModSearch(Collection<String> keepOn) {
        CallerBlocks.Callers callers = findCallers();
        this.tellIfUnprompted(callers);
        List<String> kept = List.copyOf(keepOn);
        return supplyOnGame(() -> {
            HotwireEngine engine = findEngine();
            if (engine == null || engine.findParts() == null) {
                return engine == null ? Lang.get("hotwire.api.starting") : engine.getSwitchRefusal();
            }
            String refused = ApiConsent.findRefusal(engine, false);
            if (refused != null) {
                return refused;
            }
            if (BrokenModRun.getCurrent() != null) {
                return Lang.get("hotwire.api.search_running");
            }
            if (engine.getProgress().isBusy()) {
                return Lang.get("hotwire.screen.still_switching");
            }
            BrokenModPlan plan = BrokenModRun.plan(engine, kept, callers.mods());
            if (plan.tested().isEmpty()) {
                return Lang.get("hotwire.find.nothing");
            }
            LOGGER.info("[Hotwire] {} started a search for the broken mod over {} mods",
                    Objects.requireNonNullElse(callers.findAsker(), "a mod"), plan.tested().size());
            BrokenModRun.start(engine, plan);
            return "";
        });
    }

    @Override
    public Optional<BrokenModSearchRun> findBrokenModSearch() {
        return Optional.ofNullable(BrokenModRun.getCurrent());
    }

    @Override
    public Registration addBrokenModListener(Runnable listener) {
        BrokenModRun.setOnChange(EngineApi::tellSearchMoved);
        return SEARCH_LISTENERS.add(listener, Owners.findModOrShipper(listener.getClass()));
    }

    private static void tellSearchMoved() {
        HotwireEngine engine = findEngine();
        if (engine != null) {
            SEARCH_LISTENERS.tell("a search for the broken mod", engine::isOn, Runnable::run);
        }
    }

    @Override
    public List<String> findCutOffSearch() {
        HotwireEngine engine = findEngine();
        return engine == null || BrokenModRun.getCurrent() != null ? List.of() : BrokenModRun.findCutOff(engine);
    }

    @Override
    public void turnCutOffBackOn() {
        this.endCutOff(true);
    }

    @Override
    public void leaveCutOffOff() {
        this.endCutOff(false);
    }

    private void endCutOff(boolean on) {
        HotwireEngine engine = findConsented();
        if (engine != null) {
            Games.getNow().runOnGame(() -> {
                if (BrokenModRun.getCurrent() != null) {
                    return;
                }
                if (on) {
                    BrokenModRun.turnCutOffOn(engine);
                } else {
                    engine.setSearchSetup(List.of());
                }
            });
        }
    }

    private static <T> CompletableFuture<T> supplyOnGame(Supplier<T> work) {
        return Games.isStarted() ? CompletableFuture.supplyAsync(work, Games.getNow()::runOnGame)
                : CompletableFuture.completedFuture(work.get());
    }

    private static CompletableFuture<String> changeProfile(String name, boolean known, ProfileStep step) {
        CompletableFuture<String> said = new CompletableFuture<>();
        Runnable change = () -> {
            HotwireEngine engine = findEngine();
            if (engine == null) {
                said.complete(Lang.get("hotwire.api.starting"));
                return;
            }
            String refused = ApiConsent.findRefusal(engine, false);
            try {
                said.complete(refused != null ? refused
                        : known && !engine.profiles.getNames().contains(name)
                                ? Lang.get("hotwire.api.no_profile", name) : step.run(engine, engine.profiles));
            } catch (IOException | RuntimeException e) {
                said.complete(Lang.get("hotwire.profiles.failed", e.getMessage()));
            }
        };
        if (Games.isStarted()) {
            Games.getNow().runOnGame(change);
        } else {
            change.run();
        }
        return said;
    }

    private interface ProfileStep {
        String run(HotwireEngine engine, ProfileStore store) throws IOException;
    }

    private record ProfileChange(ChangePlan plan, String name, List<String> looks) implements ChangePlan {
        @Override
        public boolean canApply() {
            return this.plan.canApply();
        }

        @Override
        public Reason getReason() {
            return this.plan.getReason();
        }

        @Override
        public List<String> getLines() {
            return Stream.concat(this.plan.getLines().stream(), this.looks.stream()).toList();
        }

        @Override
        public List<String> getBlockers() {
            return this.plan.getBlockers();
        }

        @Override
        public CompletableFuture<SwitchResult> accept() {
            HotwireEngine engine = findEngine();
            if (engine == null || !this.plan.canApply()) {
                return this.plan.accept();
            }
            return CompletableFuture.runAsync(() -> {
                if (!BrokenModRun.isUnderWay()) {
                    engine.noteProfile(this.name);
                }
            }, Games.getNow()::runOnGame).thenCompose(any -> this.plan.accept());
        }

        @Override
        public boolean needsReopen() {
            return this.plan.needsReopen();
        }

        @Override
        public boolean canWaitForNextStart() {
            return this.plan.canWaitForNextStart();
        }

        @Override
        public CompletableFuture<SwitchResult> acceptAtNextStart() {
            return this.plan.acceptAtNextStart();
        }

        @Override
        public void cancel() {
            this.plan.cancel();
        }
    }
}
