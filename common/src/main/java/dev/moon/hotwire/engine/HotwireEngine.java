package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.add.WorldBackups;
import dev.moon.hotwire.api.ChangeRequest;
import dev.moon.hotwire.api.Reason;
import dev.moon.hotwire.api.SwitchResult;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.concurrent.Steps;
import dev.moon.hotwire.concurrent.Tasks;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.config.ProfileLooks;
import dev.moon.hotwire.config.ProfileReturn;
import dev.moon.hotwire.config.ProfileStore;
import dev.moon.hotwire.config.SettingsSection;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.modrinth.Channel;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.GameEnvironment;
import dev.moon.hotwire.report.GameLog;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.ReportZips;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.seam.PlayerMods;
import dev.moon.hotwire.seam.SharedChange;
import dev.moon.hotwire.seam.SharedMod;
import dev.moon.hotwire.store.ModStore;
import dev.moon.hotwire.store.UpdateCheck;
import dev.moon.hotwire.switching.CheckedResult;
import dev.moon.hotwire.switching.LastSwitch;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.PlayerMessages;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.switching.SwitchHistory;
import dev.moon.hotwire.telemetry.ProblemSender;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.AddMode;
import dev.moon.hotwire.ui.AddPreview;
import dev.moon.hotwire.ui.CacheHost;
import dev.moon.hotwire.ui.JarHost;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.LoadingScreen;
import dev.moon.hotwire.ui.ModScreen;
import dev.moon.hotwire.ui.ModScreenGame;
import dev.moon.hotwire.ui.StoreCacheView;
import dev.moon.hotwire.ui.list.Badges;
import dev.moon.hotwire.ui.list.ModCatalog;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import dev.moon.hotwire.ui.pages.SessionReport;
import dev.moon.hotwire.ui.pages.StorePage;
import dev.moon.hotwire.ui.panels.BrokenModRun;
import dev.moon.hotwire.ui.panels.DeletePanel;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.IconSource;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.PendingChanges;
import dev.moon.hotwire.update.SwapAtClose;
import dev.moon.hotwire.update.SwapProblems;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateMethod;
import dev.moon.hotwire.update.UpdateOffer;
import dev.moon.hotwire.update.UpdatePreview;
import dev.moon.hotwire.update.UpdateQueue;
import dev.moon.hotwire.update.UrgentUpdate;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class HotwireEngine implements ModScreenGame, AutoCloseable {
    private final EngineScreens engineScreens = new EngineScreens(this);

    public sealed interface Bound {
        record Ready(JvmParts parts) implements Bound {
        }

        record Refused(String why) implements Bound {
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(HotwireEngine.class);

    private final InstalledMods installed;
    private final HostOffers hostOffers;
    private final Bound bound;
    final Progress progress;
    final ReportZips zips;
    private final UpdateFolders updateFolders;
    final UpdateQueue updateQueue;
    private final PendingChanges pending;
    final ProfileStore profiles;
    private final HotwireSettings settings;
    final EngineGame units;
    private static final int MANY_COPIES = 2;

    private final Map<String, List<List<String>>> stoppedJoins = new ConcurrentHashMap<>();
    private final ProfileReturn profileReturn = new ProfileReturn();

    private CompletableFuture<?> goingBack = CompletableFuture.completedFuture(null);
    private final DevControls dev;
    final Tasks tasks = new Tasks(1, Games.getNow()::runOnGame);
    final ApiState api = new ApiState();
    @Nullable ModScreen screen;

    ModScreen.@Nullable Place lastPlace;

    @Nullable Object under;
    final StoreJars storeJars;
    final SelfUpdateRequests selfUpdate;
    final StoreScreens stores;
    private final JarRequests jars;
    private final ModRows rows;
    private final IconSource icons;
    private final ModChanges changes;
    private final CacheFillControl cacheFill = new CacheFillControl(this::findParts, this::findStoreCacheView,
            this::getPending);
    private final SettingsScreens configScreens;
    private final DisabledMods disabled;
    private final SwitchRequests switches;
    private final FolderJars folderJars;
    private final WatchedJars watchedJars;
    private final ModDeletes deletes;

    private PendingChanges getPending() {
        return this.pending;
    }

    public HotwireEngine(InstalledMods installed, Progress progress, GameReports reports, UpdateFolders folders,
            UpdateQueue queue, HotwireSettings settings, IconSource icons, Bound bound, EngineGame units) {
        this.units = units;
        this.hostOffers = new HostOffers(this, installed);
        this.installed = installed;
        this.configScreens = units.makeSettingsScreens(this::isOn, this::nameOfMod,
                text -> this.showMessage(text, true), classes -> {
                    if (bound instanceof Bound.Ready ready) {
                        ready.parts().adds().getApplier().getRebuilder().getHooks().onGenerated(classes);
                    }
                });
        PlayerMessages.setListed(installed::isTopLevel);
        this.icons = icons;
        this.settings = settings;
        this.progress = progress;
        this.zips = new ReportZips(reports, this::getMods, installed::isAddedThisSession, new GameEnvironment(
                installed, FabricLoader.getInstance().getConfigDir().resolve("hotwire/settings.json")));
        this.updateFolders = folders;
        this.updateQueue = queue;
        this.pending = new PendingChanges(queue, folders);
        this.bound = bound;
        this.dev = units.makeDevControls(settings, this.tasks, new DevEngine(this::findParts, this::getSwitchRefusal,
                installed), this.engineScreens::makeDeveloperSettings);

        if (bound instanceof Bound.Ready ready) {
            ready.parts().instrumentation().addTransformer(ready.parts().loadTimeMixer());
            units.stopEarlyLoads();
        }
        this.changes = new ModChanges(this.findParts(), this.getSwitchRefusal(), installed, this.tasks,
                new NextStartQueue(installed, queue, folders));
        this.storeJars = new StoreJars(installed, this.changes, this::findHost, () -> this.screen,
                this::getStore, this::showMessage, progress, this::refreshScreen);
        this.stores = new StoreScreens(this, installed, this.storeJars, icons);
        this.storeJars.setDrained(this.stores::addNextOfMany, this.stores::hasMany);
        this.selfUpdate = new SelfUpdateRequests(this.storeJars, () -> this.screen, this::showMessage, units,
                this.tasks, this::findQueuedHotwire);

        Channel.setAllowed(() -> switch (settings.getUpdateChannel()) {
            case RELEASE -> List.of("release");
            case BETA -> List.of("release", "beta");
            case ALPHA -> List.of("release", "beta", "alpha");
        });
        UpdateCheck.setIgnored(settings::getIgnoredUpdates);
        if (settings.isUpdateCheckOn()) {
            this.selfUpdate.start();
        }
        this.jars = new JarRequests(this, this.changes, progress, this.tasks, this.storeJars);
        this.rows = new ModRows(installed, this::isOn, this.pending, this::findParts);

        units.tellWorldClosedTo(closed -> {
            this.engineScreens.onWorldClosed(closed);
            if (!closed) {
                this.forgetWorld();
            }
        });

        Runnable classPathChanged = () -> { };
        if (bound instanceof Bound.Ready ready) {
            classPathChanged = ready.parts().adds().getApplier().getRebuilder().copy()::markClassPathChanged;
        }
        this.disabled = new DisabledMods(installed, settings, folders.mods(), this::showMessage,
                (jar, then) -> this.jars.add(jar, AddMode.NOW, false, (result, said) -> then.accept(result)),
                classPathChanged, queue);
        this.switches = new SwitchRequests(this, this.tasks, installed, settings, this.disabled, () -> this.screen,
                this::showMessage);
        this.profiles = new ProfileStore(FabricLoader.getInstance().getConfigDir().resolve("hotwire/profiles.txt"));
        ProfileLooks.Side looks = units.makeLookSide();
        if (looks != null) {
            this.profiles.getLooks().setSide(looks);
        }
        this.folderJars = new FolderJars(folders.mods(), installed, queue, progress, this::findHost);
        this.watchedJars = new WatchedJars(this, this.jars, folders.mods(),
                FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("watched"));

        Path watched = settings.getWatchedFolder();
        if (watched != null) {
            this.watchedJars.watch(watched);
        }
        this.deletes = new ModDeletes(installed, this.disabled, this.pending, this::findParts,
                FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("added").resolve("deleted"));
    }

    public List<String> findRunningOlder() {
        long started = ManagementFactory.getRuntimeMXBean().getStartTime();
        Set<String> ran = this.updateQueue.getRanNew();
        List<String> older = new ArrayList<>();
        for (UpdateQueue.Entry entry : this.updateQueue.getEntries()) {
            if (entry.queuedAtMillis() < started && ran.contains(entry.modId())) {
                older.add(entry.name() + " " + entry.fromVersion() + " (" + entry.toVersion() + ")");
            }
        }
        return older;
    }

    private static void tellSwapProblems(Path lastClose, List<UpdateQueue.Entry> queued) {
        List<String> problems = new ArrayList<>();

        String lastLine = "no log";
        try {
            if (Files.isRegularFile(lastClose)) {
                String log = Files.readString(lastClose);
                problems.addAll(SwapProblems.findInLog(log));
                lastLine = log.strip().lines().reduce((first, second) -> second).orElse("an empty log");
            }
        } catch (IOException e) {
            LOGGER.debug("[Hotwire] the last close's log could not be read: {}", e.toString());
        }

        long started = ManagementFactory.getRuntimeMXBean().getStartTime();
        List<String> missed = SwapProblems.findMissed(queued, started);
        if (problems.isEmpty() && missed.isEmpty()) {
            return;
        }

        if (problems.isEmpty()) {
            LOGGER.info("[Hotwire] the last close did not put everything in place: never tried: {}; its log ended: {}",
                    missed, lastLine);
        } else {
            LOGGER.warn("[Hotwire] the last close did not put everything in place: {}; never tried: {}; its log"
                    + " ended: {}", new Telemetry.Plain(SwapProblems.tellWithoutFolders(problems)), missed,
                    new Telemetry.Plain(String.valueOf(lastLine)));
        }
        String what = missed.isEmpty() ? Lang.get("hotwire.swap.failed_detail")
                : Lang.get("hotwire.swap.missed_detail", String.join(", ", missed));
        Notices.show(Notice.ofBad(Lang.get("hotwire.swap.failed_title"), what));
    }

    public void cleanUpdateFolders() {
        Thread.ofPlatform().name("hotwire-clean-updates").daemon().start(this::cleanUpdateFoldersNow);
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void cleanUpdateFoldersNow() {
        try {
            Path hotwire = FabricLoader.getInstance().getGameDir().resolve("hotwire");
            SwapAtClose.saveLastLogs(this.updateFolders.swapper(), hotwire.resolve("logs"));
            tellSwapProblems(hotwire.resolve("logs").resolve(SwapAtClose.LAST_LOGS), this.updateQueue.getEntries());
            this.pending.cleanAtStart(hotwire.resolve("store"), hotwire.resolve("added"),
                    this.getSettings().isOldJarsKept());
        } catch (AccessDeniedException e) {
            LOGGER.info("[Hotwire] the update folders under {} could not be cleaned: {}", this.updateFolders.staging(),
                    e.toString());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the update folders under {} could not be cleaned", this.updateFolders.staging(), e);
        }
    }

    boolean isInModsFolder(Path jar) {
        Path folder = jar.toAbsolutePath().normalize().getParent();
        return folder != null && folder.equals(this.updateFolders.mods().toAbsolutePath().normalize());
    }

    public void open() {
        this.showScreen();
        boolean batch = this.storeJars.hasQueued();

        this.storeJars.offerNext();
        if (!batch) {
            this.folderJars.offerNext();
        }
    }

    void showScreen() {
        Games.getNow().showScreen(this.engineScreens.makeScreen(Games.getNow().isHotwireShown() ? this.under
                : this.units.findOpenScreen()));
    }

    @Override
    public void updateFromStore(UpdateOffer offer) {
        this.updateAllFromStore(List.of(offer));
    }

    @Override
    public List<String> getIgnoredUpdates() {
        return this.getSettings().getIgnoredUpdates();
    }

    @Override
    public void setIgnoredUpdates(List<String> ignored) {
        this.getSettings().setIgnoredUpdates(ignored);
    }

    @Override
    public void checkForUpdates() {
        if (this.storeJars.checkAgain()) {
            this.selfUpdate.checkAgain();
        }
    }

    @Override
    public void updateAllFromStore(List<UpdateOffer> offers) {
        this.storeJars.updateAll(offers);
    }

    public List<String> findSwitchable() {
        return this.installed.getGraph().getIds().stream().filter(ModPolicy::isSwitchable).toList();
    }

    public DevControls getDevControls() {
        return this.dev;
    }

    public Set<String> findUses(String mod) {
        JvmParts parts = this.findParts();
        return parts == null || this.installed.getGraph().find(mod).isPresent() ? this.installed.getGraph().getUses(mod)
                : parts.runner().getSwitcher().findUses(mod);
    }

    @Override
    public void close() {
        closeEach(this.units::markClosing, this.settings::finishWriting, this.dev::close, this.folderJars::close,
                this.watchedJars::close);
        JvmParts parts = this.findParts();
        if (parts != null) {
            closeEach(() -> parts.runner().getSwitcher().getFiller().pause(true));
        }

        Set<String> off = parts == null ? Set.of() : parts.runner().getSwitcher().getOff();

        CloseGuard.watch(Thread.currentThread(), !off.isEmpty());

        closeEach(this.disabled::close, LastingMods::close, Tripwire::closeAll, () -> this.units.runGameStopping(off),
                this.tasks::close, this.icons::close, LoadedClassBytes::closeDefined, SwapAtClose::onGameStop);
    }

    private static void closeEach(Runnable... steps) {
        try {
            Steps.runEach(steps);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] a part did not close; the rest did", e);
        }
    }

    JvmParts requireSwitching() {
        return switch (this.bound) {
            case Bound.Ready ready -> ready.parts();
            case Bound.Refused refused -> throw new IllegalStateException(refused.why());
        };
    }

    public @Nullable JvmParts findParts() {
        return this.bound instanceof Bound.Ready ready ? ready.parts() : null;
    }

    String getSwitchRefusal() {
        return this.bound instanceof Bound.Refused refused ? refused.why() : "";
    }

    public @Nullable Path findJarOf(String id) {
        return this.installed.findJarOf(id);
    }

    public HotwireSettings getSettings() {
        return this.settings;
    }

    public boolean isOn(String id) {
        JvmParts parts = this.findParts();
        return !this.installed.isDisabled(id) && (parts == null || parts.runner().getSwitcher().isOn(id));
    }

    public boolean isOnAndStaying(String id) {
        JvmParts parts = this.findParts();
        return this.isOn(id) && (parts == null || !parts.runner().getSwitcher().isLeaving(id));
    }

    boolean isWorldLocked() {
        return this.settings.getInWorld() == HotwireSettings.InWorld.OFF && Games.getNow().getWorld() != null;
    }

    public void showMessage(String text, boolean bad) {
        this.showMessage(text, bad, "");
    }

    public void showMessage(String text, boolean bad, String hint) {
        GameLog.LOGGER.info("[Hotwire] told the player: {}", text);
        ModScreen current = this.screen;
        if (current != null && Games.getNow().isHotwireShown()) {
            current.showMessage(text, bad, hint);
        } else {
            this.units.showChat(text, bad, hint);
        }
    }

    void showSwitched(String text, String hint, boolean off, List<String> switched) {
        ModScreen current = this.screen;
        if (current != null && Games.getNow().isHotwireShown()) {
            GameLog.LOGGER.info("[Hotwire] told the player: {}", text);
            current.showSwitched(text, hint, off, switched);
        } else {
            LastSwitch.note(off, switched, this.getProgress().snapshot().run(), text);
            this.showMessage(text, false, hint);
        }
    }

    public void refreshScreen() {
        ModScreen current = this.screen;
        if (current != null) {
            current.onSwitched();
        } else {
            BrokenModRun.checkWithNoScreen(this);
        }
    }

    public CompletableFuture<SwitchResult> switchFor(boolean off, List<String> ids) {
        return this.switches.switchFor(off, ids, true);
    }

    public ModChanges getChanges() {
        return this.changes;
    }

    public CheckedResult switchNow(boolean off, List<String> ids) {
        return this.switches.switchNow(this.requireSwitching().runner(), off, ids);
    }

    public String measureSearches(List<String> mods, int times) {
        return this.requireSwitching().runner().measureSearches(mods, times);
    }

    public ModTripwire getTripwire() {
        return this.requireSwitching().runner().getTripwire();
    }

    public ModSwitcher.Result dryRunOff(String id) {
        return this.requireSwitching().runner().getSwitcher().dryRun(List.of(id), true);
    }

    @Override
    public void cancelReopen() {
        this.storeJars.endReopenWait(true);
    }

    @Override
    public String describeWorldBackups() {
        WorldBackups.Copies there = this.units.findWorldBackups();
        return there == null || there.count() < MANY_COPIES ? "" : Lang.get("hotwire.reopen.backups_there",
                there.count(), Math.max(1, there.bytes() / (1024 * 1024)));
    }

    @Override
    public void openWorldBackups() {
        WorldBackups.Copies there = this.units.findWorldBackups();
        if (there != null) {
            Games.getNow().openFolder(there.folder());
        }
    }

    @Override
    public void backUpBeforeReopen(boolean backup) {
        this.units.setBackupWanted(backup);
    }

    @Override
    public void holdCacheFill(boolean held) {
        JvmParts parts = this.findParts();
        if (parts != null) {
            parts.runner().getSwitcher().getFiller().hold(held);
        }
    }

    @Override
    public void keepOff(List<String> ids) {
        this.disabled.keepOff(ids);
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public void switchWithReopen(boolean off, List<String> ids) {
        this.switches.switchWithReopen(this.requireSwitching().runner(), off, ids, true, SwitchHistory.Cause.PLAYER,
                "");
    }

    CompletableFuture<SwitchResult> switchWithReopenFor(boolean off, List<String> ids, SwitchHistory.Cause cause,
            String by) {
        return this.switches.switchWithReopen(this.requireSwitching().runner(), off, ids, false, cause, by);
    }

    void noteAsked(List<String> switched, boolean off, SwitchHistory.Cause cause, String by) {
        SwitchHistory.get().record(switched, off, System.currentTimeMillis(), cause, by);
        if (cause == SwitchHistory.Cause.PLAYER) {
            this.switches.followInProfile(switched, off);
        }
    }

    @Override
    public CompletableFuture<Path> writeReportZip(String title, String why) {
        return EngineApi.onGame(this.engineScreens.writeReportZip(title, why));
    }

    public @Nullable CheckedResult runSwitchWithReopen(boolean off, List<String> ids)
            throws InterruptedException {
        return SwitchRequests.runSwitchWithReopen(this.requireSwitching().runner(), off, ids, true);
    }

    public List<String> getDryRunCandidates() {
        return this.installed.getTopLevel().stream().filter(ModPolicy::isSwitchable).toList();
    }

    ModGraph getGraph() {
        return this.installed.getGraph();
    }

    @Nullable ModManifest findDisabledManifest(String id) {
        return this.installed.findDisabled(id).orElse(null);
    }

    public @Nullable String findCopyOf(String id) {
        return this.installed.findCopyOf(id);
    }

    public Map<String, String> getCopies() {
        return this.installed.getCopies();
    }

    public String nameOfMod(String id) {
        return this.installed.nameOf(id);
    }

    @Override
    public List<ModStatus> getMods() {
        return this.rows.getMods();
    }

    @Override
    public List<ModStatus> getDeletedMods() {
        return this.rows.getDeleted();
    }

    @Override
    public List<SwitchHistory.Entry> findHistory(String id) {
        return SwitchHistory.get().find(id);
    }

    @Override
    public ModCatalog getCatalog() {
        return new InstalledModCatalog(this.installed, this::isOn, this::isWorldLocked, this.settings, id -> {
            JvmParts parts = this.findParts();
            return parts == null ? List.of() : parts.runner().getSwitcher().planOff(List.of(id)).order();
        });
    }

    @Override
    public Badges getBadges() {
        return this.rows.getBadges();
    }

    @Override
    public Set<String> getModsWithSettings() {
        return this.configScreens.findOpenable();
    }

    @Override
    public boolean openSettings(String id) {
        return this.configScreens.open(id);
    }

    @Override
    public List<Downloads.Job> findUpdateDownloads() {
        return this.storeJars.findDownloads();
    }

    @Override
    public Canvas.@Nullable Image findIcon(String id) {
        return this.icons.of(id);
    }

    @Override
    public Progress getProgress() {
        return this.progress;
    }

    @Override
    public boolean isFirstOpenAccepted() {
        return this.settings.isPromptAccepted(getMajorVersion());
    }

    @Override
    public void acceptFirstOpen() {
        this.settings.acceptPrompt(getMajorVersion());
    }

    @Override
    public boolean isChoicesMade() {
        return this.settings.isChoicesMade();
    }

    @Override
    public void markChoicesMade() {
        this.settings.markChoicesMade();
    }

    @Override
    public boolean isSendProblemsDue() {
        return ProblemSender.isOffered() && !this.settings.isSendProblemsAsked(ProblemSender.WORDING);
    }

    @Override
    public void answerSendProblems(boolean yes) {
        ProblemSender sender = ProblemSender.get();
        if (sender != null) {
            sender.answer(yes);
        }
    }

    @Override
    public void playSound(LoadingScreen.Cue cue, float pitch) {
        if (!this.settings.isSoundOn()) {
            return;
        }
        this.units.playSound(cue, pitch);
    }

    @Override
    public String findDescription(String id) {
        return FabricLoader.getInstance().getModContainer(id)
                .map(mod -> mod.getMetadata().getDescription().strip()).orElse("");
    }

    @Override
    public Set<String> findWithWorldContent() {
        JvmParts parts = this.findParts();
        return parts == null ? Set.of() : parts.runner().findWithWorldContent(
                this.installed.getTopLevel().stream().filter(this::isOn).toList());
    }

    @Override
    public Set<String> findRestartOnly() {
        JvmParts parts = this.findParts();
        return parts == null ? Set.of() : parts.runner().getSwitcher().getRestartOnly().keySet();
    }

    @Override
    public List<String> getStayedOn() {
        JvmParts parts = this.findParts();
        return parts == null ? List.of() : parts.runner().getSwitcher().getStayedOn();
    }

    @Override
    public boolean isAddAsked(Path jar) {
        return this.settings.isAddAsked() && !this.storeJars.isUnasked(jar);
    }

    @Override
    public boolean isTourSeen() {
        return this.settings.isTourSeen();
    }

    @Override
    public void markTourSeen() {
        this.settings.markTourSeen();
    }

    @Override
    public boolean isDownloadsWarned() {
        return this.settings.isDownloadsWarned();
    }

    @Override
    public void markDownloadsWarned() {
        this.settings.markDownloadsWarned();
    }

    @Override
    public String findNewerHotwire() {
        return this.selfUpdate.findNewer();
    }

    @Override
    public String findQueuedHotwire() {
        return this.updateQueue.getEntries().stream().filter(entry -> entry.modId().equals(GameNames.HOTWIRE))
                .map(UpdateQueue.Entry::toVersion).findFirst().orElse("");
    }

    @Override
    public String findHotwireChanges() {
        return this.selfUpdate.findChanges();
    }

    public void showUpdateInChat() {
        if (this.getSettings().isUpdateCheckOn()) {
            this.selfUpdate.showInChat();
        }
    }

    @Override
    public void updateHotwireAtNextStart() {
        this.selfUpdate.updateAtNextStart(this::getPendingChanges, null);
    }

    void updateHotwireAtNextStart(CompletableFuture<SwitchResult> done) {
        this.selfUpdate.updateAtNextStart(this::getPendingChanges, done);
    }

    private static String getMajorVersion() {
        String version = LoadedMods.findVersion(GameNames.HOTWIRE, "0");
        return version.split("[.+-]", 2)[0];
    }

    private StoreCacheView findStoreCacheView() {
        return this.stores.getCacheView();
    }

    @Override
    public CacheHost getCaches() {
        return this.cacheFill;
    }

    @Override
    public List<SettingsSection> getSettingsSections() {
        return this.settings.getSections(DevSetups.get());
    }

    public void watchFolder(@Nullable Path folder) {
        boolean watched = this.watchedJars.watch(folder);
        this.settings.setWatchedFolder(watched ? folder : null);
        if (folder != null) {
            this.showMessage(Lang.get(watched ? "hotwire.settings.watched.on" : "hotwire.settings.watched.not_folder",
                    String.valueOf(folder.getFileName())), !watched);
        }
        this.refreshScreen();
    }

    @Override
    public void chooseSetting(String option, int choice) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.SETTING, option + ":" + choice);
        if (option.equals(HotwireSettings.WATCHED_FOLDER)) {
            if (choice == 0) {
                this.watchFolder(null);
            } else {
                this.units.chooseFolder(this::watchFolder,
                        () -> this.showMessage(Lang.get("hotwire.settings.watched.no_picker"), true));
            }
            journal.end(ActionJournal.Outcome.DONE);
            return;
        }
        this.settings.choose(option, choice);
        ModPolicy.setNestedJars(this.settings.getNestedJars());
        JvmParts parts = this.findParts();
        if (parts != null && option.equals(HotwireSettings.NESTED_JARS)) {
            parts.runner().getSwitcher().replan(ModPolicy.makePlannerFor(this.installed.getGraph()));
        }
        journal.end(ActionJournal.Outcome.DONE);
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public void turnOff(List<String> ids) {
        this.switches.switchFor(true, ids, false);
    }

    @Override
    public String findOnWarning(List<String> ids) {
        JvmParts parts = this.findParts();
        if (parts == null) {
            return "";
        }
        return parts.runner().getSwitcher().findConflicts(ids).stream().map(pair -> Lang.get("hotwire.on.conflicts",
                this.nameOfMod(pair.mod()), this.nameOfMod(pair.other()))).distinct()
                .collect(Collectors.joining(" "));
    }

    @Override
    public String findCrashedOnWarning(List<String> ids) {
        long started = ManagementFactory.getRuntimeMXBean().getStartTime();
        return ids.stream().filter(id -> SwitchHistory.get().isCrashedOffSince(id, started))
                .map(id -> Lang.get("hotwire.on.crashed", this.nameOfMod(id))).collect(Collectors.joining(" "));
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public void turnOn(List<String> ids) {
        this.switches.switchFor(false, ids, false);
    }

    public CompletableFuture<SwitchResult> switchForServer(boolean off, List<String> ids) {
        return this.switches.switchFor(off, ids, true);
    }

    @Override
    public List<Progress.Entry> previewOff(List<String> ids) {
        JvmParts parts = this.findParts();
        return parts == null ? List.of() : parts.runner().getSwitcher().previewOff(ids);
    }

    public void onWorldOpened() {
        JvmParts parts = this.findParts();
        if (parts != null) {
            parts.runner().onWorldOpened();
        }
    }

    @Override
    public String describeOthers() {
        Game game = Games.getNow();
        if (!game.isWorldShared()) {
            return "";
        }
        int others = game.countOthers();
        if (others == 0) {
            return Lang.get("hotwire.shared.reopen_ends");
        }
        return others == 1 ? Lang.get("hotwire.shared.reopen_other") : Lang.get("hotwire.shared.reopen_others", others);
    }

    void shareWithOthers(SharedChange.Kind kind, List<String> mods, String project) {
        Game game = Games.getNow();
        if (game.countOthers() == 0) {
            return;
        }
        List<String> theirs = mods.stream().filter(game::isUsedByOthers).toList();
        if (!theirs.isEmpty()) {
            game.tellOthers(Lang.get("hotwire.shared.others_changed", PlayerMessages.joinNames(theirs,
                    this::nameOfMod)));
        }
        List<SharedChange> changes = new ArrayList<>();
        for (String mod : mods) {
            SharedChange change = SharedChange.of(kind, mod, project, "");
            if (change != null) {
                changes.add(change);
            }
        }
        game.offerOthers(changes);
    }

    public void onHostChanged(List<SharedChange> told) {
        this.hostOffers.take(told);
    }

    private volatile List<PlayerMods> players = List.of();

    public void onPlayersChanged(List<PlayerMods> heard) {
        Map<UUID, PlayerMods> before = new HashMap<>();
        this.players.forEach(one -> before.put(one.player(), one));
        boolean changed = !this.players.equals(heard);
        this.players = List.copyOf(heard);
        if (changed) {
            EngineApi.tellPlayersChanged();
        }
        Map<String, SharedMod> own = new HashMap<>();
        for (PlayerMods player : heard) {
            PlayerMods last = before.get(player.player());
            if (!player.sharing() || (last != null && last.mods().equals(player.mods()))) {
                continue;
            }
            if (own.isEmpty()) {
                this.findOwnMods().forEach(mod -> own.put(mod.mod(), mod));
            }
            int differing = player.countDiffering(own);
            if (differing > 0) {
                String title = last == null ? Lang.get("hotwire.players.notice_joined", player.name())
                        : Lang.get("hotwire.players.notice_changed", player.name());
                Notices.show(new Notice(Notice.Kind.ASK, title, Lang.get("hotwire.players.notice_line", differing),
                        "players " + player.player()));
            }
        }
    }

    @Override
    public List<PlayerMods> findPlayers() {
        return this.players;
    }

    @Override
    public boolean isHostingShared() {
        return Games.getNow().isWorldShared();
    }

    @Override
    public List<SharedMod> findOwnMods() {
        Map<String, String> projectOf = new HashMap<>(this.storeJars.getCheck().findProjectById());
        this.storeJars.getCheck().getIdByProject().forEach((project, id) -> projectOf.putIfAbsent(id, project));
        ModCatalog catalog = this.getCatalog();
        List<SharedMod> mine = new ArrayList<>();
        for (ModStatus mod : this.getMods()) {
            if (catalog.isHidden(mod.id()) || catalog.isLibrary(mod.id())) {
                continue;
            }
            SharedMod shared = SharedMod.of(mod.id(), mod.on(), mod.version(), projectOf.getOrDefault(mod.id(), ""));
            if (shared != null) {
                mine.add(shared);
            }
        }
        return mine;
    }

    @Override
    public boolean isSharingMods() {
        return this.settings.isSharingMods();
    }

    @Override
    public void setSharingMods(boolean share) {
        this.settings.setSharingMods(share);
    }

    @Override
    public void matchPlayer(List<SharedMod> chosen) {
        List<String> adds = new ArrayList<>();
        ChangeRequest request = this.findMatchRequest(chosen, adds);
        this.hostOffers.apply(request, adds, (lines, yes, no) -> {
            ModScreen open = this.screen;
            if (open == null) {
                no.run();
            } else {
                open.confirmHost(lines, yes, no);
            }
        }, () -> { });
    }

    public ChangeRequest findMatchRequest(List<SharedMod> chosen, List<String> adds) {
        ChangeRequest request = new ChangeRequest();
        for (SharedMod mod : chosen) {
            boolean here = this.installed.find(mod.mod()).isPresent();
            if (!here && !mod.project().isEmpty()) {
                request = request.add(mod.project(), "");
                adds.add(mod.mod());
            } else if (here && mod.on() != this.isOn(mod.mod())) {
                request = mod.on() ? request.on(mod.mod()) : request.off(mod.mod());
            }
        }
        return request;
    }

    @Override
    public List<SharedChange> findHostChanges() {
        return this.hostOffers.getWaiting();
    }

    @Override
    public void matchHost(List<SharedChange> shown) {
        this.hostOffers.match(shown, (lines, yes, no) -> {
            ModScreen open = this.screen;
            if (open == null) {
                no.run();
            } else {
                open.confirmHost(lines, yes, no);
            }
        });
    }

    @Override
    public void dropHostChanges() {
        this.hostOffers.clear();
    }

    @Override
    public void prepareAhead(List<String> ids, boolean off) {
        JvmParts parts = this.findParts();
        if (!off && (this.disabled.isRenaming() || ids.stream().anyMatch(this.installed::isDisabled))) {
            return;
        }
        if (parts != null) {
            parts.runner().prepareAhead(ids, off);
        }
    }

    @Override
    public void applyProfile(String name, ProfileStore.ProfilePlan plan) {
        this.noteProfile(name);
        this.applyPlan(plan, SwitchHistory.Cause.PROFILE, name);
    }

    void noteProfile(@Nullable String name) {
        try {
            this.profiles.setCurrent(name);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the profile picked could not be written down", e);
        }
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void applyPlan(ProfileStore.ProfilePlan plan, SwitchHistory.Cause cause, String by) {
        this.runPlan(plan, cause, by);
    }

    private CompletableFuture<SwitchResult> runPlan(ProfileStore.ProfilePlan plan, SwitchHistory.Cause cause,
            String by) {
        return this.switches.run(runner -> {
            CheckedResult off = runner.turnOff(plan.turnOff());
            SwitchHistory.get().recordDone(off.result(), cause, by);
            if (PlayerMessages.isBad(off.result()) || plan.turnOn().isEmpty()) {
                return off;
            }
            CheckedResult on = runner.turnOn(plan.turnOn());
            SwitchHistory.get().recordDone(on.result(), cause, by);
            return on;
        });
    }

    @Override
    public @Nullable String findJoinedAddress() {
        return this.units.findJoinedAddress();
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public boolean switchBeforeJoining(String address, Runnable join) {
        if (!this.goingBack.isDone()) {
            this.goingBack.whenComplete((any, error) -> Games.getNow().runOnGame(() -> {
                if (!this.switchBeforeJoining(address, join)) {
                    join.run();
                }
            }));
            return true;
        }
        String name = this.profiles.findFor(address);
        ProfileStore.ProfilePlan plan = name == null ? null : this.planProfile(name);
        if (name == null || plan == null || plan.isEmpty() || this.findParts() == null) {
            return false;
        }

        if (List.of(plan.turnOff(), plan.turnOn()).equals(this.stoppedJoins.remove(address))) {
            LOGGER.info("[Hotwire] {} is joined without the rest of the profile {}: the player joined again", address,
                    name);
            return false;
        }

        if (BrokenModRun.isUnderWay()) {
            if (plan.turnOff().isEmpty()) {
                return false;
            }
            this.holdJoin(address, name, plan, Lang.get("hotwire.api.searching"));
            return true;
        }
        LOGGER.info("[Hotwire] the profile {} is switched to before joining {}: {}", name, address, plan.describe());
        Notices.show(Notice.ofAsk(Lang.get("hotwire.profiles.before_join", name),
                Lang.get("hotwire.profiles.offer_how", plan.describe())));
        this.profileReturn.note(this.profiles, name, this.findProfileMods(), this::isOn);
        this.noteProfile(name);
        this.runPlan(plan, SwitchHistory.Cause.PROFILE, name).whenComplete((result, error) ->
                Games.getNow().runOnGame(() -> {
                    ProfileStore.ProfilePlan left = this.planProfile(name);
                    if (error == null && left.isEmpty()) {
                        join.run();
                        return;
                    }
                    this.holdJoin(address, name, left, error != null ? String.valueOf(error.getMessage())
                            : result.message());
                }));
        return true;
    }

    private void holdJoin(String address, String name, ProfileStore.ProfilePlan left, String why) {
        LOGGER.info("[Hotwire] the join of {} is held: the profile {} is not fully in: {}", address, name, why);
        this.stoppedJoins.put(address, List.of(left.turnOff(), left.turnOn()));
        Notices.show(Notice.ofAsk(Lang.get("hotwire.profiles.join_held", name), why + " "
                + Lang.get("hotwire.profiles.join_held_again")));
    }

    ProfileStore.ProfilePlan planProfile(String name) {
        return this.profiles.planFor(name, this.findProfileMods(), this::isOn);
    }

    List<String> findProfileMods() {
        ModCatalog catalog = this.getCatalog();
        List<String> ids = new ArrayList<>();
        for (ModStatus mod : this.getMods()) {
            if (!catalog.isHidden(mod.id()) && !catalog.isLibrary(mod.id())) {
                ids.add(mod.id());
            }
        }
        return ids;
    }

    public void offerProfileHere() {
        String address = this.findJoinedAddress();
        String name = address == null ? null : this.profiles.findFor(address);
        if (name == null || BrokenModRun.isUnderWay()) {
            return;
        }
        ProfileStore.ProfilePlan plan = this.planProfile(name);
        if (plan.isEmpty()) {
            return;
        }
        LOGGER.info("[Hotwire] the profile {} is switched to for the server joined: {}", name, plan.describe());
        Notices.show(Notice.ofAsk(Lang.get("hotwire.profiles.offer", name),
                Lang.get("hotwire.profiles.offer_how", plan.describe())));
        this.profileReturn.note(this.profiles, name, this.findProfileMods(), this::isOn);
        this.applyProfile(name, plan);
    }

    public void leaveProfile(@Nullable Thread saving) {
        if (!this.settings.getSearchSetup().isEmpty() || CloseGuard.isBegun()) {
            return;
        }
        ProfileReturn.Back back = this.profileReturn.take(this.profiles, this.findProfileMods(), this::isOn);
        if (back == null || !this.settings.isProfileLeft()) {
            return;
        }
        String name = back.profile();
        ProfileStore.ProfilePlan plan = back.plan();
        if (plan.isEmpty()) {
            this.noteProfile(name);
            return;
        }
        this.goingBack = this.changes.awaitSave(saving).thenComposeAsync(ended -> {
            if (!ended) {
                return CompletableFuture.failedFuture(new IllegalStateException("the world still saves"));
            }
            LOGGER.info("[Hotwire] the server was left, so the mods go back to {}: {}",
                    name == null ? "how they were" : "the profile " + name, plan.describe());
            Notices.show(Notice.ofAsk(name == null ? Lang.get("hotwire.profiles.return_none")
                    : Lang.get("hotwire.profiles.return", name),
                    Lang.get("hotwire.profiles.offer_how", plan.describe())));
            this.noteProfile(name);
            return this.runPlan(plan, SwitchHistory.Cause.PROFILE, name == null ? "" : name);
        }, Games.getNow()::runOnGame);
    }

    @Override
    public String report() {
        return this.zips.writeAsked(Lang.get("hotwire.report.file.asked"), "The player asked for a report.");
    }

    @Override
    public void runSoon(Runnable work) {
        Games.getNow().runSoon(work);
    }

    @Override
    public void openLink(String link) {
        Games.getNow().openLink(link);
    }

    @Override
    public void showReportFile() {
        this.zips.revealLast();
    }

    @Override
    public @Nullable Path findReportFile() {
        return this.zips.findLast();
    }

    @Override
    public List<SessionReport> listSessionReports() {
        return this.zips.listThisSession();
    }

    @Override
    public void revealReport(Path file) {
        ReportZips.revealFile(file);
    }

    @Override
    public void copyText(String text) {
        Games.getNow().copyToClipboard(text);
    }

    public String writeReport(String title, String why) {
        return this.zips.write(title, why);
    }

    public void reportAfterSwitch(String title, String why) {
        FailureReports.report(this, title, why, true);
    }

    public Tasks getTasks() {
        return this.tasks;
    }

    public ReportZips getZips() {
        return this.zips;
    }

    public DisabledMods getDisabled() {
        return this.disabled;
    }

    public void forgetWorld() {
        this.hostOffers.clear();
        JvmParts parts = this.findParts();
        if (parts != null) {
            parts.runner().getSwitcher().forgetWorld();
        }
    }

    public boolean isWorldClosedForWork() {
        return this.progress.isWorldClosed();
    }

    @Override
    public @Nullable UrgentUpdate findUrgentHotwire() {
        return this.units.findUrgent();
    }

    @Override
    public List<String> getSearchPins() {
        return this.settings.getSearchPins();
    }

    @Override
    public void setSearchPins(List<String> ids) {
        this.settings.setSearchPins(ids);
    }

    @Override
    public List<String> getSearchSetup() {
        return this.settings.getSearchSetup();
    }

    @Override
    public void setSearchSetup(List<String> ids) {
        this.settings.setSearchSetup(ids);
    }

    @Override
    public void closeGame() {
        if (this.progress.isBusy() || this.api.changing.get() > 0 || Games.getNow().isServerSaving()) {
            this.showMessage(Lang.get("hotwire.close.wait"), true);
            return;
        }
        this.units.stopGame();
    }

    @Override
    public void addMod() {
        this.jars.pick(Lang.get("hotwire.add.pick"), false);
    }

    @Override
    public boolean addPackFile(Path file) {
        return this.addPack(null, file) != null;
    }

    @Nullable CompletableFuture<StoreModel.PackEnd> addPack(ModrinthClient.@Nullable Kind kind, Path file) {
        StoreModel model = this.stores.findStore().getModel();
        CompletableFuture<StoreModel.PackEnd> added = model.getPacks().addFile(kind, file);
        return added == null ? null : added.whenComplete((end, error) -> model.relist());
    }

    @Nullable JarHost findHost() {
        return this.screen;
    }

    ModScreen findReopenHost() {
        ModScreen current = this.screen;
        if (current == null) {
            Games.getNow().showScreen(this.engineScreens.makeScreen(this.under));
            current = Objects.requireNonNull(this.screen);
        }
        return current;
    }

    @Override
    public boolean canAdd() {
        return this.findParts() != null;
    }

    @Override
    public CompletableFuture<AddPreview> dryRunAdd(Path jar) {
        return this.changes.dryRunAdd(jar);
    }

    CompletableFuture<AddPreview> dryRunAdd(Path jar, List<Path> with) {
        return this.changes.dryRunAdd(jar, with);
    }

    @Override
    public void skipOffered() {
        if (this.storeJars.hasQueued()) {
            this.storeJars.offerNext();
        }
    }

    @Override
    public void add(Path jar, AddMode mode) {
        this.jars.add(jar, mode, true, (result, said) -> this.storeJars.offerNext());
    }

    @Override
    public void updateMod() {
        this.jars.pick(Lang.get("hotwire.update.pick"), true);
    }

    @Override
    public boolean canUpdate() {
        return this.findParts() != null;
    }

    @Override
    public boolean isWorldLeftOnly() {
        return this.units.isWorldLeftOnly();
    }

    @Override
    public boolean canUpdate(Path jar) {
        return this.changes.canUpdate(jar);
    }

    @Override
    public CompletableFuture<UpdatePreview> dryRunUpdate(Path jar) {
        return this.changes.dryRunUpdate(jar);
    }

    @Override
    public void update(Path jar, UpdateMethod method) {
        this.jars.update(jar, method);
    }

    @Override
    public void onDone() {
        if (this.progress.isWorldClosed()) {
            return;
        }
        Object back = this.under;
        this.forgetScreen();
        this.storeJars.clear();
        this.stores.dropMany();
        this.showBack(back);
    }

    @Override
    public void onClosed() {
        if (!this.progress.isWorldClosed() && !this.progress.isBusy() && !this.tasks.isBusy()
                && !this.storeJars.isOffering() && !this.stores.hasMany() && !BrokenModRun.isUnderWay()) {
            this.forgetScreen();
        }
    }

    private void forgetScreen() {
        if (this.screen != null) {
            this.lastPlace = this.screen.findPlace();
        }
        this.screen = null;
        this.under = null;
    }

    void showBack(@Nullable Object back) {
        JvmParts parts = this.findParts();
        this.units.showBack(back, parts == null ? Set.of() : parts.runner().getSwitcher().getOff());
    }

    @Override
    public void cleanUpEarlier(String modId) throws IOException {
        this.pending.cleanUp(modId);
    }

    public boolean isAddedThisSession(String id) {
        return this.installed.isAddedThisSession(id);
    }

    @Override
    public List<PendingChange> getPendingChanges() {
        List<PendingChange> out = new ArrayList<>(this.rows.getPendingChanges());
        out.addAll(this.disabled.getOffAtStart());
        return out;
    }

    @Override
    public void turnOffAtNextStart(List<String> ids) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.LATER_OFF, ids);
        String who = PlayerMessages.joinNames(ids, this.installed::nameOf);
        this.showMessage(Lang.get("hotwire.switch.off_at_start", who), false);

        this.disabled.turnOffAtNextStart(ids, who);
        journal.end(ActionJournal.Outcome.QUEUED);

        this.checkQueue();
        this.refreshScreen();
    }

    @Override
    public void cancelOffAtNextStart(String id) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.UNDO_LATER, id);
        this.disabled.cancelOffAtNextStart(id);
        journal.end(ActionJournal.Outcome.DONE);
        this.refreshScreen();
    }

    @Override
    public void cancelPending(String id) throws IOException {
        this.pending.cancel(id);
        this.checkQueue();
        this.storeJars.dropUnqueued(this.getPendingChanges());
    }

    public void checkQueue() {
        JvmParts parts = this.findParts();
        if (parts != null) {
            parts.updates().checkQueue().values().forEach(why -> this.showMessage(why, true));
        }
    }

    public void checkQueueAfterOff() {
        JvmParts parts = this.findParts();
        if (parts != null) {
            List<String> said = List.copyOf(parts.updates().checkQueue().values());
            if (!said.isEmpty()) {
                Games.getNow().runOnGame(() -> said.forEach(why -> this.showMessage(why, true)));
            }
        }
    }

    @Override
    public void removeCopy(String id) throws IOException {
        this.rows.removeCopy(id);
        this.checkQueue();
    }

    @Override
    public boolean canDelete(String id) {
        Path jar = this.installed.findFolderJarOf(id);
        return jar != null && !this.isRunning(id) && this.installed.isTopLevel(id) && this.isInModsFolder(jar)
                && !ModPolicy.isGuarded(id);
    }

    private boolean isRunning(String id) {
        return this.isOn(id) || this.getCopies().entrySet().stream()
                .anyMatch(copy -> copy.getValue().equals(id) && this.isOn(copy.getKey()));
    }

    @Override
    @SuppressWarnings("FutureReturnValueIgnored")
    public void deleteMod(String id) {
        this.delete(id).thenAccept(result -> {
            if (!result.appliedNow().contains(id)) {
                this.showMessage(result.message(), true);
            }
        });
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    CompletableFuture<SwitchResult> delete(String id) {
        CompletableFuture<SwitchResult> ended = new CompletableFuture<>();

        this.tasks.submit("delete " + id, () -> {
            if (!this.canDelete(id)) {
                return SwitchResult.ofRefusal(Reason.REFUSED, this.describeUndeletable(id));
            }
            String name = this.nameOfMod(id);
            String said = this.deletes.delete(id);
            if (!this.installed.isDeleted(id)) {
                return SwitchResult.ofRefusal(Reason.REFUSED, said);
            }
            boolean now = said.isEmpty();
            return new SwitchResult(SwitchResult.Kind.DONE, List.of(), now ? Lang.get("hotwire.api.deleted", name,
                    DeletePanel.nameBin()) : said, now ? List.of(id) : List.of(), now ? List.of() : List.of(id));
        }, result -> {
            ModStore store = this.getStore();
            if (store != null && this.installed.isDeleted(id)) {
                this.storeJars.getCheck().getIdByProject().forEach((project, mod) -> {
                    if (mod.equals(id)) {
                        store.getModel().markRemoved(project);
                    }
                });
            }
            this.refreshScreen();
            this.api.rowsSeen.clear();
            ended.complete(result);
        }).whenComplete((any, error) -> {
            if (error != null) {
                ended.completeExceptionally(error);
            }
        });
        return ended;
    }

    private String describeUndeletable(String id) {
        if (ModPolicy.isGuarded(id)) {
            return Lang.get("hotwire.api.never");
        }
        if (!this.installed.isInstalled(id)) {
            return Lang.get("hotwire.switch.not_installed", id);
        }
        return Lang.get(this.isRunning(id) ? "hotwire.api.delete_on" : "hotwire.api.delete_none", this.nameOfMod(id));
    }

    public EngineScreens getScreens() {
        return this.engineScreens;
    }

    @Override
    public void revertAtNextStart(String id) throws IOException {
        this.rows.revertAtNextStart(id);
        this.checkQueue();
    }

    public @Nullable ModScreen getScreen() {
        return this.screen;
    }

    public UpdateCheck getUpdateCheck() {
        return this.storeJars.getCheck();
    }

    public boolean updateById(String id) {
        return this.storeJars.updateById(id);
    }

    public CompletableFuture<String> findUpdateAllRun() {
        return this.storeJars.getAll().getLast().thenApply(StoreUpdates.Ran::describe);
    }

    public @Nullable ModStore getStore() {
        return this.stores.getStore();
    }

    ModStore findStore() {
        return this.stores.findStore();
    }

    void add(Path jar, AddMode mode, Consumer<ModAdder.Result> then) {
        this.jars.add(jar, mode, false, true, (result, said) -> then.accept(result));
    }

    void addSaying(Path jar, AddMode mode, BiConsumer<ModAdder.Result, String> then) {
        this.jars.add(jar, mode, false, true, then);
    }

    @Override
    public void openStore() {
        this.stores.openStoreNow("", this.under);
    }

    @Override
    public String getHotwireVersion() {
        return LoadedMods.findVersion(GameNames.HOTWIRE, "");
    }

    @Override
    public boolean isModsInColumns() {
        return this.settings.isModsInColumns();
    }

    @Override
    public void setModsInColumns(boolean inColumns) {
        this.settings.setModsInColumns(inColumns);
    }

    @Override
    public boolean isSmallRows() {
        return this.settings.isSmallRows();
    }

    @Override
    public boolean isDetailsOnHover() {
        return this.settings.isDetailsOnHover();
    }

    @Override
    public boolean isStoreEndless() {
        return this.settings.isStoreEndless();
    }

    @Override
    public boolean isShowingSides() {
        return this.settings.isSideBadgesOn();
    }

    @Override
    public @Nullable String findProjectOf(String id) {
        String project = this.storeJars.getCheck().findProjectById().get(id);
        if (project != null) {
            return project;
        }
        return this.storeJars.getCheck().getIdByProject().entrySet().stream()
                .filter(entry -> entry.getValue().equals(id)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    @Override
    public void openVersions(String projectId, String title) {
        this.stores.openVersionsNow(projectId, title, this.under);
    }

    public void openStoreNow(String words) {
        this.stores.openStoreNow(words, this.under);
    }

    public @Nullable StorePage findShownStore() {
        return this.stores.findShown();
    }

    void addWith(Path jar, List<Path> with) {
        this.changes.addWith(jar, with);
    }

    void addTogether(List<Path> jars, Runnable otherwise, Runnable then) {
        this.jars.addTogether(jars, otherwise, then);
    }

    boolean isInstalledJar(Path jar) {
        return this.changes.isInstalledJar(jar);
    }

    public void addManyFromStoreNow(List<String> projectIds) {
        this.stores.addManyFromStoreNow(projectIds, this.under);
    }

    public void addFromStoreNow(String projectId, String versionId) {
        this.stores.addFromStoreNow(projectId, versionId, this.under);
    }
}
