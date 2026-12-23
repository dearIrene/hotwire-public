package dev.moon.hotwire.ui;

import dev.moon.hotwire.config.ProfileStore;
import dev.moon.hotwire.config.SettingOption;
import dev.moon.hotwire.config.SettingsSection;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.seam.SharedChange;
import dev.moon.hotwire.switching.LastSwitch;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.NoticeBar;
import dev.moon.hotwire.ui.notices.Notices;
import dev.moon.hotwire.ui.pages.AboutPage;
import dev.moon.hotwire.ui.pages.CachePage;
import dev.moon.hotwire.ui.pages.HistoryPage;
import dev.moon.hotwire.ui.pages.ModsPage;
import dev.moon.hotwire.ui.pages.PendingPage;
import dev.moon.hotwire.ui.pages.PlayersPage;
import dev.moon.hotwire.ui.pages.ReportPage;
import dev.moon.hotwire.ui.pages.SettingsPage;
import dev.moon.hotwire.ui.pages.StorePage;
import dev.moon.hotwire.ui.pages.UpdatesPage;
import dev.moon.hotwire.ui.panels.AddPanel;
import dev.moon.hotwire.ui.panels.AlsoOffPanel;
import dev.moon.hotwire.ui.panels.CarriedPanel;
import dev.moon.hotwire.ui.panels.ChoicesPanel;
import dev.moon.hotwire.ui.panels.ClosePanel;
import dev.moon.hotwire.ui.panels.CrashPanel;
import dev.moon.hotwire.ui.panels.DeletePanel;
import dev.moon.hotwire.ui.panels.DownloadsWarningPanel;
import dev.moon.hotwire.ui.panels.FindBrokenPanel;
import dev.moon.hotwire.ui.panels.FirstOpenPanel;
import dev.moon.hotwire.ui.panels.HostPanel;
import dev.moon.hotwire.ui.panels.PrivacyPolicyPanel;
import dev.moon.hotwire.ui.panels.ProfilesPanel;
import dev.moon.hotwire.ui.panels.ReopenPanel;
import dev.moon.hotwire.ui.panels.SelfUpdatePanel;
import dev.moon.hotwire.ui.panels.SendProblemsPanel;
import dev.moon.hotwire.ui.panels.SpotlightPanel;
import dev.moon.hotwire.ui.panels.SurePanel;
import dev.moon.hotwire.ui.panels.TourPanel;
import dev.moon.hotwire.ui.panels.UpdatePanel;
import dev.moon.hotwire.ui.panels.UpdateSummaryPanel;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Colors;
import dev.moon.hotwire.ui.widgets.Deck;
import dev.moon.hotwire.ui.widgets.Element;
import dev.moon.hotwire.ui.widgets.Entrance;
import dev.moon.hotwire.ui.widgets.Kit;
import dev.moon.hotwire.ui.widgets.Line;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Part;
import dev.moon.hotwire.ui.widgets.Push;
import dev.moon.hotwire.ui.widgets.Scroll;
import dev.moon.hotwire.ui.widgets.Shapes;
import dev.moon.hotwire.ui.widgets.StoreIcons;
import dev.moon.hotwire.ui.widgets.Tabs;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.UpdateMethod;
import dev.moon.hotwire.update.UpdateOffer;
import dev.moon.hotwire.update.UrgentUpdate;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

public final class ModScreen implements JarHost {
    private static final int GLOW_BACKDROP = 0x900A0810;
    private boolean glowing;

    static final int SEARCH = 0;
    static final int MODS = 1;

    static final int STORE = 2;
    static final int HISTORY = 3;
    static final int CACHE = 4;
    static final int PLAYERS = 5;
    static final int REPORT = 6;
    static final int SETTINGS = 7;
    static final int ABOUT = 8;
    private static final int TABS = ABOUT + 1;

    private static final String[] TAB_NAMES = {"hotwire.screen.search", "hotwire.screen.mods", "hotwire.screen.store",
        "hotwire.screen.history_short", "hotwire.screen.switch_cache_short", "hotwire.screen.players_short",
        "hotwire.screen.report_short", "hotwire.screen.advanced_short", "hotwire.screen.about_short"};
    private static final String[] TAB_ICONS = {Icons.SEARCH, Icons.MODS, Icons.STORE, Icons.HISTORY, Icons.CACHE,
        Icons.PLAYERS, Icons.REPORT, Icons.SETTINGS, Icons.ABOUT};

    final ModScreenGame game;
    private final Root root = new Root();
    final ModsPage mods;
    private final PendingPage pending;
    final Tabs rail = Kit.tabs(Tabs.Look.RAIL, this::pickRail);
    private final Deck deck;
    private final Part tree;
    private float backdropShown = 1;
    private final NoticeBar message = new NoticeBar(this.root::openDownloads);
    private final UpdatesPage updates;
    final LoadingScreen progress;
    private final AddPanel addPanel;
    private final UpdatePanel updatePanel;
    private final CachePage cache;
    private final HistoryPage history = new HistoryPage(ZoneId.systemDefault());
    private final PlayersPage players;
    private final List<Element> panels;
    private final ReopenPanel reopenPanel;
    private final AlsoOffPanel alsoOffPanel;
    private final SurePanel surePanel;
    private final DeletePanel deletePanel;
    private final CrashPanel crashPanel;
    private final ProfilesPanel profilesPanel;
    private final CarriedPanel carriedPanel;
    private final HostPanel hostPanel;
    final SettingsPage settings;
    private final ReportPage report;

    private static final float ROWS_IN_BY = 6;
    private final FirstOpenPanel firstOpen;
    private final ChoicesPanel choices;
    private final SendProblemsPanel sendProblems;
    private final PrivacyPolicyPanel policy;
    private final DownloadsWarningPanel downloadsWarning;
    private final Entrance entrance = new Entrance();

    private @Nullable Runnable leaving;
    private final TourPanel tour;
    private final SelfUpdatePanel selfUpdate;
    public final FindBrokenPanel findBroken;
    private final PendingActions pendingActions;
    private final SpotlightPanel spotlight = new SpotlightPanel(this::findEverything);
    private final ClosePanel closePanel = new ClosePanel(this::closeForPending);
    private final UpdateSummaryPanel updateSummary = new UpdateSummaryPanel(() -> this.pickRail(HISTORY));

    private final Line storeSlot = Kit.column().cross(Line.Cross.STRETCH);

    private final Deck storeArea;
    private Push addLocal = Kit.push("", () -> { });
    private @Nullable StorePage store;

    private float storeResume;
    private int pendingCount;
    private List<UpdateOffer> foundOffers = List.of();
    private boolean offersChecked;

    private int undoRun = -1;
    private int historyRun = -1;

    private int resumeTab = -1;
    private int width;
    private int height;

    public ModScreen(ModScreenGame game, ProfileStore profiles) {
        this.game = game;
        this.mods = new ModsPage(this, game, profiles, this.root);
        this.pending = new PendingPage(this::actOnPending, this::cleanUpEarlier, game::findIcon,
                ZoneId.systemDefault(), this::askToClose, this.history);
        for (int tab = 0; tab < TAB_NAMES.length; tab++) {
            this.rail.tab(Lang.get(TAB_NAMES[tab]), TAB_ICONS[tab], tab >= REPORT);
        }
        this.rail.choose(MODS);
        this.cache = new CachePage(game.getCaches());
        this.updates = new UpdatesPage(game::updateFromStore, game::updateAllFromStore, game::findIcon,
                game::checkForUpdates, game::findUpdateDownloads, game::getIgnoredUpdates, game::setIgnoredUpdates,
                () -> this.pickRail(MODS));
        this.progress = new LoadingScreen(game.getProgress(), game::playSound);
        this.progress.showIconsFrom(game::findIcon);
        this.addPanel = new AddPanel(this::confirmAdd, game::addMod, this::skipOffered, game::isAddAsked, () -> {
            this.closePanels();
            this.openSettings();
        }, game::isWorldLeftOnly);
        this.updatePanel = new UpdatePanel(this::confirmUpdate, game::updateMod, this::skipOffered);
        this.pendingActions = new PendingActions(game, this::showMessage);
        this.reopenPanel = new ReopenPanel(game::describeOthers, game::describeWorldBackups, game::openWorldBackups,
                offer -> {
            this.closePanels();
            Path jar = offer.jar();

            if (offer.isReopening()) {
                this.game.backUpBeforeReopen(offer.backup());
            }
            if (offer.nextStart()) {
                this.game.turnOffAtNextStart(offer.ids());
            } else if (jar != null) {
                this.game.add(jar, AddMode.SAVE_AND_REOPEN);
            } else {
                this.game.switchWithReopen(offer.off(), offer.ids());
            }
        }, () -> {
            this.closePanels();
            this.game.cancelReopen();
        });
        this.alsoOffPanel = new AlsoOffPanel(game::turnOff, this::callOff, game.getProgress(), game::findIcon);
        this.surePanel = new SurePanel(ids -> {
            this.closePanels();
            this.game.turnOn(ids);
        }, this::callOff);
        this.profilesPanel = new ProfilesPanel(profiles, this.mods, game::findJoinedAddress, this::closePanels);
        this.carriedPanel = new CarriedPanel(ids -> {
            this.closePanels();
            this.turnOffAsking(ids);
        }, this::callOff, game::findIcon, game.getCatalog()::name);
        this.hostPanel = new HostPanel(shown -> {
            this.closePanels();
            this.runAfterWarning(() -> game.matchHost(shown));
        }, () -> {
            this.closePanels();
            game.dropHostChanges();
        }, game.getCatalog()::name, game::findIcon);
        this.tour = new TourPanel(game::markTourSeen);
        this.downloadsWarning = new DownloadsWarningPanel(game::markDownloadsWarned, this::closePanels);
        this.deletePanel = new DeletePanel(game::deleteMod, this::closePanels);

        this.crashPanel = new CrashPanel(game::findIcon, id -> game.getCatalog().isOn(id), caught -> {
            this.closePanels();
            if (game.getCatalog().isOn(caught.id())) {
                this.turnOffAsking(List.of(caught.id()));
            } else {
                game.turnOffAtNextStart(List.of(caught.id()));
            }
        }, this::reportCaughtCrash, this::closePanels);

        this.choices = new ChoicesPanel(game::getSettingsSections, game::chooseSetting,
                () -> game.playSound(LoadingScreen.Cue.MOD, 1.3f), () -> {
            game.playSound(LoadingScreen.Cue.ADDED, 1);
            game.markChoicesMade();
            this.presentSendProblems();
        }, () -> game.openLink(SettingsPage.DISCORD));

        this.policy = new PrivacyPolicyPanel(this::presentSendProblems, game::openLink, game::runSoon);
        this.sendProblems = new SendProblemsPanel(() -> {
            game.answerSendProblems(true);
            this.presentTour();
        }, () -> {
            game.answerSendProblems(false);
            this.presentTour();
        }, this.policy::present, () -> game.openLink(SettingsPage.DISCORD));
        this.firstOpen = new FirstOpenPanel(() -> {
            game.acceptFirstOpen();
            this.presentChoices();
        });
        this.selfUpdate = new SelfUpdatePanel(game::updateHotwireAtNextStart, this::closePanels,
                game::closeGame);
        this.findBroken = new FindBrokenPanel(this, game);
        this.settings = new SettingsPage(this::chooseSetting, link -> {
            if (link.equals(SettingsPage.PRIVACY)) {
                this.policy.present();
            } else {
                game.openLink(link);
            }
        }, this::leave);
        this.report = new ReportPage(game::report, game::showReportFile, game::openLink, game::findReportFile,
                game::copyText, game::listSessionReports, game::revealReport);
        this.players = new PlayersPage(game);
        this.storeArea = Kit.deck(this.storeSlot, this.updates.part);
        this.deck = Kit.deck(this.mods.part, this.pending.part, this.report.part, this.settings.part,
                this.cache.part, this.storeArea, this.players.part,
                new AboutPage(game.getHotwireVersion(), game::openLink).part);
        this.tree = Kit.row(this.rail, this.deck).cross(Line.Cross.STRETCH);

        this.root.getBase().add(this.tree);
        this.message.riseFromBottom(26, () -> this.rail.getWidth());
        this.root.getBase().add(this.message);

        this.panels = List.of(this.findBroken, this.addPanel, this.updatePanel, this.progress,
                this.reopenPanel, this.carriedPanel, this.alsoOffPanel, this.surePanel, this.firstOpen,
                this.choices, this.sendProblems, this.policy,
                this.tour,
                this.selfUpdate, this.profilesPanel, this.hostPanel, this.downloadsWarning, this.deletePanel,
                this.crashPanel, this.spotlight);
        this.panels.forEach(this.root.getModal()::add);
        this.root.getModal().add(this.closePanel);
        this.root.getModal().add(this.updateSummary);
        this.presentFirst();
        this.showNewerHotwire();
        this.offerHostChanges();
        this.findBroken.resume();
        this.root.focus(this.mods.search);
        this.pendingCount = game.getPendingChanges().size();
    }

    public static final class Icons {
        static final String SEARCH = "search";
        public static final String MODS = "mods";
        public static final String STORE = "store";
        public static final String UPDATES = "updates";
        public static final String ADD = "add";
        public static final String PENDING = "pending";
        static final String CACHE = "cache";
        static final String HISTORY = "dev_history";
        static final String PLAYERS = "players";
        static final String REPORT = "report";
        static final String SETTINGS = "settings";
        static final String ABOUT = "about";
    }

    public boolean pressRail(int index) {
        return this.rail.press(index);
    }

    public void pickTab(int index) {
        this.pickRail(index);
    }

    private void pickRail(int index) {
        switch (index) {
            case SEARCH -> this.spotlight.present();
            case MODS -> this.turnTo(MODS, 0);
            case STORE -> this.runAfterWarning(this.game::openStore);
            case HISTORY -> {
                this.pending.set(this.game.getPendingChanges());
                this.refreshHistory();
                this.turnTo(HISTORY, 1);
            }
            case CACHE -> this.turnTo(CACHE, 4);
            case PLAYERS -> {
                this.players.refresh();
                this.turnTo(PLAYERS, 6);
            }
            case REPORT -> this.turnTo(REPORT, 2);
            case SETTINGS -> this.openSettings();
            case ABOUT -> this.turnTo(ABOUT, 7);
            default -> { }
        }
    }

    private List<SpotlightPanel.Hit> findEverything() {
        List<SpotlightPanel.Hit> all = new ArrayList<>();
        String page = Lang.get("hotwire.spotlight.page");
        boolean noPlayers = this.game.findPlayers().isEmpty() && !this.game.isHostingShared() && this.deck.getAt() != 6;
        for (int tab = MODS; tab < TAB_NAMES.length; tab++) {
            int at = tab;
            if (tab != PLAYERS || !noPlayers) {
                all.add(new SpotlightPanel.Hit(Lang.get(TAB_NAMES[tab]), page, TAB_ICONS[tab], () -> null,
                        () -> this.rail.press(at)));
            }
        }
        String setting = Lang.get("hotwire.spotlight.setting");
        for (SettingsSection section : this.game.getSettingsSections()) {
            for (SettingOption option : section.options()) {
                all.add(new SpotlightPanel.Hit(option.label(), setting, Icons.SETTINGS, () -> null, () -> {
                    if (this.rail.press(SETTINGS)) {
                        this.settings.find(option.label());
                    }
                }));
            }
        }
        String mod = Lang.get("hotwire.spotlight.mod");
        for (ModStatus one : this.game.getMods()) {
            if (!this.game.getCatalog().isHidden(one.id())) {
                all.add(new SpotlightPanel.Hit(one.name(), mod, Icons.MODS, () -> this.game.findIcon(one.id()), () -> {
                    if (this.rail.press(MODS)) {
                        this.mods.find(one.name());
                    }
                }));
            }
        }
        return all;
    }

    public void runAfterWarning(Runnable download) {
        if (this.game.isDownloadsWarned()) {
            download.run();
        } else {
            this.downloadsWarning.present(download);
        }
    }

    private void turnTo(int tab, int page) {
        this.resumeTab = -1;
        if (tab == REPORT) {
            this.report.refreshSession();
        }

        boolean down = tab >= this.rail.getChosen();
        this.rail.choose(tab);
        this.mods.popup.dismiss();
        if (tab != MODS) {
            this.mods.dropFound();
        }
        if (tab != SETTINGS) {
            this.settings.dropFound();
        }
        this.deck.turnTo(page, down);
        StorePage shop = this.store;
        this.root.focus(tab == SETTINGS ? this.settings.search
                : tab == STORE && shop != null ? shop.search : this.mods.search);
    }

    @SuppressWarnings("ReferenceEquality")
    public void showStore(StoreModel model, StorePage.Game store, StoreIcons icons, String loader,
            String gameVersion) {
        StorePage shop = this.store;
        if (shop == null || shop.model != model) {
            if (shop != null) {
                this.root.getModal().remove(shop.few);
                this.root.getMenus().remove(shop.popup);
            }

            this.addLocal = Kit.push(Lang.get("hotwire.store.add_local"), this.game::addMod);
            shop = new StorePage(model, store, icons, loader, gameVersion, this.root, this::leave,
                    this.addLocal, this::showMessage);
            shop.whenColumnsPicked(this.game::setModsInColumns);
            if (this.storeResume > 0) {
                shop.resumeAt(this.storeResume);
            }
            this.store = shop;
            this.storeSlot.clear().with(shop.part);
            this.root.getModal().add(shop.few).setBounds(0, 0, this.width, this.height);
        }
        this.storeArea.turnTo(0);
        this.turnTo(STORE, 5);
    }

    public @Nullable StorePage findShownStore() {
        return this.deck.getAt() == 5 && this.storeArea.getAt() == 0 ? this.store : null;
    }

    private void closeStorePage() {
        StorePage shop = this.store;
        if (shop != null) {
            shop.detail.dismiss();
        }
    }

    public void showCrashReport(String where, boolean ours, boolean notOurs) {
        boolean froze = where.contains(Lang.get("hotwire.report.file.last_freeze"));
        String title = "hotwire.report.crash_unsure_title";
        if (froze) {
            title = "hotwire.report.freeze_title";
        } else if (ours) {
            title = "hotwire.report.crash_title";
        } else if (notOurs) {
            title = "hotwire.report.crash_not_ours_title";
        }
        String blame = "hotwire.report.crash_unsure_blame";
        if (froze || ours) {
            blame = "hotwire.report.crash_blame";
        } else if (notOurs) {
            blame = "hotwire.report.crash_not_ours_blame";
        }
        this.report.show(Lang.get(title), where, Lang.get(blame));
        this.turnTo(REPORT, 2);
    }

    public void showFailureReport(String failed, String where) {
        this.report.show(Lang.get("hotwire.report.failure_title"), where, failed);
        this.turnTo(REPORT, 2);
    }

    private void reportCaughtCrash(CrashPanel.Caught caught) {
        this.closePanels();
        this.report.show(Lang.get("hotwire.report.title"), caught.where(), "");
        this.turnTo(REPORT, 2);
    }

    public void showCaughtCrash(CrashPanel.Caught caught) {
        this.crashPanel.present(caught);
    }

    public Root getRoot() {
        return this.root;
    }

    public void resize(int width, int height) {
        this.width = width;
        this.height = height;
        this.root.resize(width, height);
        this.message.setBounds(0, 0, width, height);
        this.panels.forEach(panel -> panel.setBounds(0, 0, width, height));
        this.closePanel.setBounds(0, 0, width, height);
        this.updateSummary.setBounds(0, 0, width, height);
        StorePage shop = this.store;
        if (shop != null) {
            shop.few.setBounds(0, 0, width, height);
        }
    }

    public void drawGlow(Canvas canvas, long nowNanos, double mouseX, double mouseY) {
        this.glowing = true;
        float drop = this.entrance.findDrop(nowNanos);
        if (drop < 1) {
            canvas.pushClip(0, 0, this.width, Math.round(drop * this.height));
        }
        this.root.drawGlow(canvas);
        if (drop < 1) {
            canvas.popClip();
        }
        if (mouseX >= 0 && mouseY >= 0) {
            Shapes.fill(canvas, (float) mouseX, (float) mouseY, (float) mouseX + 2.5f, (float) mouseY + 2.5f,
                    Palette.ACCENT);
        }
    }

    public void drawFrame(Canvas canvas, long nowNanos, double mouseX, double mouseY) {
        if (this.resumeTab >= 0) {
            int tab = this.resumeTab;
            this.resumeTab = -1;
            this.pickRail(tab);
        }
        if (this.undoRun >= 0 && this.game.getProgress().snapshot().run() != this.undoRun) {
            this.undoRun = -1;
            this.message.dropOffer();
        }

        int run = this.game.getProgress().snapshot().run();
        if (run != this.historyRun) {
            this.historyRun = run;
            this.refreshHistory();
        }
        this.refreshRail();

        if (this.spotlight.open() && this.root.getModal().getChildren().stream()
                .anyMatch(panel -> panel != this.spotlight && panel.open())) {
            this.spotlight.dismiss();
        }
        Scroll.notePage(this.deck.getX(), this.deck.getX() + this.deck.getWidth());
        this.mods.refresh(nowNanos);
        this.updates.refresh(nowNanos, this.deck.getAt() == 5 && this.storeArea.getAt() == 1);
        if (this.deck.getAt() == 4) {
            this.cache.refresh(nowNanos);
        }
        if (this.deck.getAt() == 6) {
            this.players.refresh();
        }
        int others = this.game.findPlayers().size();
        this.rail.setBadge(PLAYERS, others > 0 ? String.valueOf(others) : "", Palette.ON);

        this.rail.setHidden(PLAYERS, others == 0 && !this.game.isHostingShared() && this.deck.getAt() != 6);
        StorePage shop = this.findShownStore();
        if (shop != null) {
            shop.setEndless(this.game.isStoreEndless());
            shop.syncColumns(this.game.isModsInColumns());
            shop.setDetailsOnHover(this.game.isDetailsOnHover());
            shop.refresh();
        }
        this.entrance.start(nowNanos);
        float drop = this.entrance.findDrop(nowNanos);
        float clock = this.entrance.findRowClock(nowNanos);
        this.mods.rows.setRowClock(clock < ROWS_IN_BY ? Math.max(0, clock) : -1);
        this.mods.grid.setRowClock(clock < ROWS_IN_BY ? Math.max(0, clock) : -1);
        this.tree.setAlpha(this.entrance.findShown(nowNanos));
        if (drop < 1) {
            canvas.pushClip(0, 0, this.width, Math.round(drop * this.height));
        }

        canvas.fill(0, 0, this.width, this.height, Colors.fade(this.glowing ? GLOW_BACKDROP : Palette.BACKDROP,
                this.backdropShown));
        this.glowing = false;
        this.tree.layIfChanged(canvas, 0, 0, this.width, this.height);
        this.root.drawFrame(canvas, nowNanos, mouseX, mouseY);
        if (drop < 1) {
            canvas.popClip();
        }

        Runnable then = this.leaving;
        if (then != null && this.entrance.isClosed(nowNanos)) {
            this.leaving = null;
            then.run();
        }
    }

    public void leave(Runnable then) {
        if (!this.entrance.isPlayed()) {
            then.run();
        } else if (this.entrance.close(System.nanoTime())) {
            this.leaving = then;
        }
    }

    public void setBackdropShown(float shown) {
        this.backdropShown = shown;
    }

    public float findStaying(long nowNanos) {
        return this.entrance.findStaying(nowNanos);
    }

    public void playEntrance() {
        this.entrance.play();
    }

    public void leave() {
        this.leave(this.game::onDone);
    }

    public void onClosed() {
        this.game.onClosed();
    }

    private void refreshRail() {
        boolean idle = this.isIdle();
        CacheFill fill = this.game.getCaches().getCacheFill();
        this.rail.setCount(HISTORY, this.pendingCount);
        this.rail.setBadge(CACHE, fill != null && fill.outdated() ? "!" : "", Palette.WARN);
        for (int tab = 0; tab < TABS; tab++) {
            this.rail.setActive(tab, idle);
        }
        this.addLocal.active(idle && this.game.canAdd());
    }

    public void showMessage(String text, boolean bad) {
        this.message.show(text, bad, "");
    }

    @Override
    public void showMessage(String text, boolean bad, String hint) {
        this.message.show(text, bad, hint);
    }

    public void showSwitched(String text, String hint, boolean off, List<String> switched) {
        int run = this.game.getProgress().snapshot().run();
        this.undoRun = run;
        LastSwitch.note(off, switched, run, text);
        LastSwitch.Entry made = new LastSwitch.Entry(off, switched, run, text);
        this.message.show(text, false, hint, new Notice.Action(Lang.get("hotwire.notice.undo"),
                () -> this.revert(made)));
        this.refreshHistory();
    }

    private void revert(LastSwitch.Entry made) {
        if (this.game.getProgress().snapshot().run() != made.run() || !this.isIdle()) {
            return;
        }
        if (made.off()) {
            this.game.turnOn(made.ids());
        } else {
            this.game.turnOff(made.ids());
        }
    }

    private void refreshHistory() {
        LastSwitch.Entry made = LastSwitch.find(this.game.getProgress().snapshot().run());
        this.history.set(Notices.getTold(), made == null ? null : made.said(), () -> {
            if (made != null) {
                this.revert(made);
            }
        });
        this.pending.showEmpty();
    }

    public void showNewerHotwire() {
        this.selfUpdate.setChanges(this.game.findHotwireChanges());
        UrgentUpdate urgent = this.game.findUrgentHotwire();
        String queued = this.game.findQueuedHotwire();
        if (urgent != null && !urgent.version().equals(queued)) {
            this.selfUpdate.presentUrgent(urgent.version(), urgent.message());
        } else if (!queued.isEmpty()) {
            this.selfUpdate.showReady(queued);
        } else if (this.game.isFirstOpenAccepted()) {
            this.selfUpdate.presentOnce(this.game.findNewerHotwire());
        }
    }

    public void showUrgentUpdate(UrgentUpdate urgent) {
        this.selfUpdate.setChanges(this.game.findHotwireChanges());
        this.selfUpdate.presentUrgent(urgent.version(), urgent.message());
    }

    public void showSelfUpdate(String version, @Nullable String urgent, String changes, int scrolled) {
        this.selfUpdate.setChanges(changes);
        if (urgent != null) {
            this.selfUpdate.presentUrgent(version, urgent);
        } else {
            this.selfUpdate.presentOnce(version);
        }
        this.selfUpdate.scrollTo(scrolled);
    }

    public void showHotwireUpdateReady(String version) {
        this.selfUpdate.showReady(version);
    }

    public void onSwitched() {
        this.pendingCount = this.game.getPendingChanges().size();
        this.showOffers();
        this.mods.onSwitched();
        this.findBroken.onSwitched();
    }

    public void openFindBroken() {
        this.openFindBroken(Set.of());
    }

    public void openFindBroken(Set<String> pinned) {
        if (this.isIdle()) {
            this.findBroken.present(pinned);
        }
    }

    public void confirmDelete(String id, String name) {
        if (this.isIdle()) {
            this.deletePanel.present(id, name);
        }
    }

    public void showAskedReport() {
        if (this.findBroken.open()) {
            this.findBroken.dismiss();
        }
        this.report.show(Lang.get("hotwire.report.title"), this.game.report(), "");
        this.turnTo(REPORT, 2);
    }

    public void showSearchReport(String name) {
        this.report.show(Lang.get("hotwire.find.report_title", name), this.game.report(), "");
        this.turnTo(REPORT, 2);
        this.showMessage(Lang.get("hotwire.find.stays_off", name), false);
    }

    public boolean pressSettings(String id) {
        if (!this.mods.hasSettings(id)) {
            return false;
        }
        this.mods.openSettings(id);
        return true;
    }

    @Override
    public void onJarFetched(Path jar, boolean update) {
        this.closeStorePage();
        if (update || this.game.canUpdate(jar)) {
            this.updatePanel.read(jar, this.game.dryRunUpdate(jar), false);
        } else {
            this.addPanel.read(jar, this.game.dryRunAdd(jar), false);
        }
    }

    void onJarToAdd(Path jar) {
        if (this.game.canUpdate(jar)) {
            this.onJarToUpdate(jar);
            return;
        }
        this.closeStorePage();
        this.addPanel.read(jar, this.game.dryRunAdd(jar));
    }

    @Override
    public void offerAdd(Path jar, CompletableFuture<AddPreview> preview) {
        this.closeStorePage();
        this.addPanel.read(jar, preview, false);
    }

    void onJarToUpdate(Path jar) {
        this.closeStorePage();
        this.updatePanel.read(jar, this.game.dryRunUpdate(jar));
    }

    @Override
    public void onJarPicked(Path jar, boolean update) {
        if (!update && !isJar(jar)) {
            this.onFilesDropped(List.of(jar));
        } else if (update) {
            this.onJarToUpdate(jar);
        } else {
            this.onJarToAdd(jar);
        }
    }

    public void onFilesDropped(List<Path> files) {
        if (this.game.getProgress().isBusy()) {
            this.showMessage(Lang.get("hotwire.screen.drop_wait"), false);
            return;
        }
        for (Path file : files) {
            if (isJar(file)) {
                this.onJarToAdd(file);
                return;
            }
        }

        boolean any = false;
        for (Path file : files) {
            any |= this.game.addPackFile(file);
        }
        if (!any) {
            this.showMessage(Lang.get("hotwire.screen.drop_jar_only"), true);
        }
    }

    private static boolean isJar(Path file) {
        return file.toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private void skipOffered() {
        this.closePanels();
        this.game.skipOffered();
    }

    private void confirmAdd(Path jar, AddMode mode) {
        this.closePanels();
        this.game.add(jar, mode);
    }

    private void confirmUpdate(Path jar, UpdateMethod method) {
        this.closePanels();
        this.game.update(jar, method);
    }

    private void presentFirst() {
        if (!this.game.isFirstOpenAccepted() || ModifiedClients.takePromptDue()) {
            this.firstOpen.present();
        } else {
            this.presentChoices();
        }
    }

    private void presentChoices() {
        if (this.game.isChoicesMade() || !this.choices.present()) {
            this.presentSendProblems();
        }
    }

    private void presentSendProblems() {
        if (this.game.isSendProblemsDue()) {
            this.sendProblems.present();
        } else {
            this.presentTour();
        }
    }

    private void presentTour() {
        if (!this.game.isTourSeen()) {
            this.tour.present();
        }
    }

    public void openSettings() {
        this.settings.set(this.game.getSettingsSections());
        this.turnTo(SETTINGS, 3);
    }

    public record Place(int tab, float scrolled, String search, Map<Integer, Float> pages) {
    }

    public Place findPlace() {
        Map<Integer, Float> pages = new HashMap<>();
        pages.put(HISTORY, this.pending.getScrolled());
        pages.put(CACHE, this.cache.getScrolled());
        pages.put(SETTINGS, this.settings.getScrolled());
        StorePage shop = this.store;
        pages.put(STORE, shop != null ? shop.getScrolled() : this.storeResume);
        return new Place(this.rail.getChosen(), this.mods.getScrolled(), this.mods.findTyped(), Map.copyOf(pages));
    }

    public void resumeFrom(Place last) {
        this.mods.resumeAt(last.scrolled());
        this.mods.resumeSearch(last.search());
        this.pending.resumeAt(last.pages().getOrDefault(HISTORY, 0f));
        this.cache.resumeAt(last.pages().getOrDefault(CACHE, 0f));
        this.settings.resumeAt(last.pages().getOrDefault(SETTINGS, 0f));
        this.storeResume = last.pages().getOrDefault(STORE, 0f);
        if (last.tab() != MODS && last.tab() != SEARCH && last.tab() != PLAYERS) {
            this.resumeTab = last.tab();
        }
    }

    public void openDeveloperSettings() {
        this.openSettings();
        this.settings.scrollToEnd();
    }

    public void scrollSettingsToEnd() {
        this.settings.scrollToEnd();
    }

    public void chooseSetting(String option, int choice) {
        this.game.chooseSetting(option, choice);
        this.settings.set(this.game.getSettingsSections());
    }

    public void setUpdates(List<UpdateOffer> offers, boolean checked) {
        this.showNewerHotwire();
        this.foundOffers = List.copyOf(offers);
        this.offersChecked = checked;
        this.showOffers();
    }

    private void showOffers() {
        Set<String> queued = new HashSet<>();
        for (PendingChange change : this.game.getPendingChanges()) {
            if (change instanceof PendingChange.Update update) {
                queued.add(update.modId());
            }
        }
        List<UpdateOffer> shown = this.foundOffers.stream().filter(offer -> !queued.contains(offer.id())).toList();
        this.updates.setOffers(shown, this.offersChecked);
        this.mods.setUpdates(shown);
        this.rail.setCount(MODS, shown.size());
    }

    public void openUpdates() {
        this.storeArea.turnTo(1);
        this.turnTo(MODS, 5);
    }

    public void openCache() {
        this.turnTo(CACHE, 4);
    }

    public void startUpdateRun(List<UpdateOffer> offers) {
        this.updates.startRun(offers);
        this.openUpdates();
    }

    public void endUpdateRun() {
        this.updates.endRun();
    }

    private void actOnPending(PendingChange change) {
        this.setPending(this.pendingActions.act(change));
    }

    private void cleanUpEarlier(String modId) {
        this.setPending(this.pendingActions.cleanUp(modId));
    }

    public void showUpdateSummary(List<String> first, List<String> now, List<String> later, List<String> not,
            Downloads.Got got) {
        this.updateSummary.open(first, now, later, not, got);
    }

    private void askToClose(List<PendingChange> waiting) {
        this.closePanel.open(waiting);
    }

    private void closeForPending() {
        if (this.game.getProgress().isBusy()) {
            this.showMessage(Lang.get("hotwire.close.wait"), true);
            return;
        }
        this.game.closeGame();
    }

    private void setPending(List<PendingChange> now) {
        this.pendingCount = now.size();
        this.showOffers();
        this.pending.set(now);
    }

    public void turnOnAsking(List<String> ids) {
        String crashed = this.game.findCrashedOnWarning(ids);
        String warning = this.game.findOnWarning(ids);
        if (!crashed.isEmpty()) {
            this.surePanel.present(ids, Lang.get("hotwire.on.crashed.title"),
                    warning.isEmpty() ? crashed : crashed + " " + warning, Lang.get("hotwire.on.crashed.ask"));
        } else if (warning.isEmpty()) {
            this.game.turnOn(ids);
        } else {
            this.surePanel.present(ids, Lang.get("hotwire.on.sure.title"), warning, Lang.get("hotwire.on.sure"));
        }
    }

    public void turnOffAsking(List<String> ids) {
        List<Progress.Entry> queue = this.game.previewOff(ids);
        if (queue.size() > ids.size()) {
            this.alsoOffPanel.open(ids, queue);
        } else {
            this.game.turnOff(ids);
        }
    }

    public void offerCarried(String id, List<String> containers) {
        this.carriedPanel.open(id, containers);
    }

    public void offerReopen(ReopenPanel.Offer offer) {
        if (this.findBroken.refuse(offer.why())) {
            this.game.cancelReopen();
            return;
        }
        this.reopenPanel.open(offer);
    }

    public void confirmHost(List<String> lines, Runnable yes, Runnable no) {
        this.closePanels();
        this.hostPanel.confirm(lines, yes, no);
    }

    public void offerHostChanges() {
        List<SharedChange> changes = this.game.findHostChanges();
        if (!changes.isEmpty() && !this.root.isModalOpen()) {
            this.hostPanel.open(changes);
        }
    }

    public boolean isIdle() {
        return !this.game.getProgress().isBusy() && !this.root.isModalOpen();
    }

    private void callOff() {
        this.closePanels();
        this.mods.clearWishes();
    }

    public void openProfiles() {
        this.closePanels();
        this.profilesPanel.present();
    }

    void closePanels() {
        this.panels.stream().filter(panel -> panel != this.progress && panel != this.firstOpen
                && panel != this.choices && panel != this.sendProblems && panel != this.policy
                && panel != this.tour && panel != this.findBroken)
                .forEach(Element::dismiss);
    }
}
