package dev.moon.hotwire.config;

import dev.moon.hotwire.plan.SwitchPlanner.NestedJars;
import dev.moon.hotwire.telemetry.ProblemSender;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Palette;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class HotwireSettings {
    public enum InWorld { AUTO, OFF }

    public enum OffLasts { SESSION, UNTIL_ON }

    public enum PauseGame { NO, YES }

    public enum KeyAlert { ON, OFF }

    public enum LeaveProfile { STAY, BACK }

    public enum SwitchSounds { ON, OFF }

    public enum SideBadges { OFF, ON }

    public enum Stars { ON, OFF }

    public enum RowSize { LARGE, SMALL }

    public enum CardDetails { SHOWN, ON_HOVER }

    public enum SwitchStyle { POWER, SLIDER }

    public enum StoreScroll { ENDLESS, PAGES }

    public enum UiStyle { HOTWIRE, MODERN_MENU }

    public enum ButtonTint {
        WEAK(0.3f), MEDIUM(0.5f), STRONG(0.75f);

        private final float strength;

        ButtonTint(float strength) {
            this.strength = strength;
        }
    }

    public enum MenuBlur {
        GAME(-1), NONE(0), LIGHT(3), MEDIUM(5), STRONG(8), FULL(10);

        private final int radius;

        MenuBlur(int radius) {
            this.radius = radius;
        }
    }

    public enum AutoFill { OFF, ON }

    public enum Developer { OFF, ON }

    public enum UpdateChecks { ON, OFF }

    public enum LiveUpdates { ON, OFF }

    public enum OldJars { CLEAN, KEEP }

    public enum AddPrompt { ALWAYS, WHEN_NEEDED }

    public enum UpdateChannel { RELEASE, BETA, ALPHA }

    public enum AntiCrash { OFF, ON }

    public enum SendProblems { OFF, ON }

    public enum DevReload { ON, OFF }

    public enum DevCatch { ON, OFF }

    public enum DevLeaks { ON, OFF }

    public enum CompareShows { ALL, TICK, FRAMES }

    public enum DevCopyRows { ON, OFF }

    public enum DevSizes { ON, OFF }

    public enum AutoRollBackMode { ON, OFF }

    public enum BuildHistory { SESSION, ALWAYS }

    public enum BuildMark { OFF, ON }

    public enum BuildLimit {
        FIVE(5), TEN(10), FIFTEEN(15), TWENTY(20), TWENTY_FIVE(25), EVERY(Integer.MAX_VALUE);

        private final int count;

        BuildLimit(int count) {
            this.count = count;
        }

        public int getCount() {
            return this.count;
        }
    }

    public enum ReloadPopups { ALL, PROBLEMS }

    static final String IN_WORLD = "in-world";
    static final String OFF_LASTS = "off-lasts";
    public static final String NESTED_JARS = "nested-jars";
    public static final String WATCHED_FOLDER = "watched-folder";
    static final String PAUSE_GAME = "pause-game";
    static final String KEY_ALERT = "key-alert";
    static final String LEAVE_PROFILE = "leave-profile";
    static final String SOUNDS = "sounds";
    static final String SIDE_BADGES = "side-badges";
    public static final String ROW_SIZE = "row-size";
    static final String UI_STYLE = "ui-style";
    static final String MENU_BLUR = "menu-blur";
    static final String BUTTON_TINT = "button-tint";
    private static final List<ButtonTint> BUTTON_TINT_ORDER = List.of(ButtonTint.WEAK, ButtonTint.MEDIUM,
            ButtonTint.STRONG);
    private static final List<String> BUTTON_TINT_CHOICES = List.of("hotwire.settings.button_tint.weak",
            "hotwire.settings.button_tint.medium", "hotwire.settings.button_tint.strong");
    static final String STARS = "stars";
    private static final List<Stars> STARS_ORDER = List.of(Stars.ON, Stars.OFF);
    private static final List<String> STARS_CHOICES = List.of("hotwire.settings.stars.on",
            "hotwire.settings.stars.off");
    static final String CARD_DETAILS = "card-details";
    private static final List<CardDetails> CARD_DETAILS_ORDER = List.of(CardDetails.SHOWN, CardDetails.ON_HOVER);
    private static final List<String> CARD_DETAILS_CHOICES = List.of("hotwire.settings.card_details.shown",
            "hotwire.settings.card_details.on_hover");
    static final String SWITCH_STYLE = "switch-style";
    private static final List<SwitchStyle> SWITCH_STYLE_ORDER = List.of(SwitchStyle.POWER, SwitchStyle.SLIDER);
    private static final List<String> SWITCH_STYLE_CHOICES = List.of("hotwire.settings.switch_style.power",
            "hotwire.settings.switch_style.slider");
    static final String STORE_SCROLL = "store-scroll";
    private static final List<StoreScroll> STORE_SCROLL_ORDER = List.of(StoreScroll.ENDLESS, StoreScroll.PAGES);
    private static final List<String> STORE_SCROLL_CHOICES = List.of("hotwire.settings.store_scroll.endless",
            "hotwire.settings.store_scroll.pages");
    static final String AUTO_FILL = "auto-fill";
    static final String DEVELOPER = "developer";
    static final String UPDATE_CHECKS = "update-checks";
    static final String LIVE_UPDATES = "live-updates";
    static final String OLD_JARS = "old-jars";
    static final String ADD_PROMPT = "add-prompt";
    static final String UPDATE_CHANNEL = "update-channel";
    static final String ANTI_CRASH = "anti-crash";
    static final String SEND_PROBLEMS = "send-problems";
    static final String DEV_RELOAD = "dev-reload";
    static final String RELOAD_POPUPS = "reload-popups";
    static final String DEV_CATCH = "dev-catch";
    static final String DEV_LEAKS = "dev-leaks";
    static final String DEV_COMPARE = "dev-compare";
    static final String DEV_COPY = "dev-copy";
    static final String DEV_SIZES = "dev-sizes";
    static final String DEV_BUILD_LIMIT = "dev-kept";
    static final String DEV_AUTO_BACK = "dev-auto-back";
    static final String DEV_HISTORY = "dev-history";
    static final String DEV_MARK = "dev-mark";

    private static final Logger LOGGER = LoggerFactory.getLogger(HotwireSettings.class);

    private static final int FORMAT = 2;
    private static final int AUTO_FILL_ON_FROM = 2;

    private static final List<String> IN_WORLD_CHOICES = List.of("hotwire.settings.in_world.off",
            "hotwire.settings.in_world.auto");

    private static final List<InWorld> IN_WORLD_ORDER = List.of(InWorld.OFF, InWorld.AUTO);
    private static final List<OffLasts> OFF_LASTS_ORDER = List.of(OffLasts.SESSION, OffLasts.UNTIL_ON);
    private static final List<String> OFF_LASTS_CHOICES = List.of("hotwire.settings.off_lasts.session",
            "hotwire.settings.off_lasts.until_on");
    private static final List<PauseGame> PAUSE_ORDER = List.of(PauseGame.NO, PauseGame.YES);
    private static final List<String> PAUSE_CHOICES = List.of("hotwire.settings.pause.no",
            "hotwire.settings.pause.yes");
    private static final List<KeyAlert> KEY_ALERT_ORDER = List.of(KeyAlert.OFF, KeyAlert.ON);
    private static final List<String> KEY_ALERT_CHOICES = List.of("hotwire.settings.key_alert.off",
            "hotwire.settings.key_alert.on");
    private static final List<LeaveProfile> LEAVE_PROFILE_ORDER = List.of(LeaveProfile.STAY, LeaveProfile.BACK);
    private static final List<String> LEAVE_PROFILE_CHOICES = List.of("hotwire.settings.leave_profile.stay",
            "hotwire.settings.leave_profile.back");
    private static final List<SwitchSounds> SOUNDS_ORDER = List.of(SwitchSounds.OFF, SwitchSounds.ON);
    private static final List<String> SOUNDS_CHOICES = List.of("hotwire.settings.sounds.off",
            "hotwire.settings.sounds.on");
    private static final List<MenuBlur> MENU_BLUR_ORDER = List.of(MenuBlur.values());
    private static final List<String> MENU_BLUR_CHOICES = List.of("hotwire.settings.menu_blur.game",
            "hotwire.settings.menu_blur.none", "hotwire.settings.menu_blur.light", "hotwire.settings.menu_blur.medium",
            "hotwire.settings.menu_blur.strong", "hotwire.settings.menu_blur.full");
    private static final List<RowSize> ROW_SIZE_ORDER = List.of(RowSize.LARGE, RowSize.SMALL);
    private static final List<String> ROW_SIZE_CHOICES = List.of("hotwire.settings.row_size.large",
            "hotwire.settings.row_size.small");
    private static final List<UiStyle> UI_STYLE_ORDER = List.of(UiStyle.HOTWIRE, UiStyle.MODERN_MENU);
    private static final List<String> UI_STYLE_CHOICES = List.of("hotwire.settings.ui_style.hotwire",
            "hotwire.settings.ui_style.modern_menu");
    private static final List<SideBadges> SIDE_BADGES_ORDER = List.of(SideBadges.OFF, SideBadges.ON);
    private static final List<String> SIDE_BADGES_CHOICES = List.of("hotwire.settings.side_badges.off",
            "hotwire.settings.side_badges.on");
    private static final List<AutoFill> AUTO_FILL_ORDER = List.of(AutoFill.OFF, AutoFill.ON);
    private static final List<String> AUTO_FILL_CHOICES = List.of("hotwire.settings.auto_fill.off",
            "hotwire.settings.auto_fill.on");
    private static final List<Developer> DEVELOPER_ORDER = List.of(Developer.OFF, Developer.ON);
    private static final List<UpdateChecks> UPDATE_CHECKS_ORDER = List.of(UpdateChecks.OFF, UpdateChecks.ON);
    private static final List<LiveUpdates> LIVE_UPDATES_ORDER = List.of(LiveUpdates.OFF, LiveUpdates.ON);
    private static final List<String> LIVE_UPDATES_CHOICES = List.of("hotwire.settings.live_updates.off",
            "hotwire.settings.live_updates.on");
    private static final List<OldJars> OLD_JARS_ORDER = List.of(OldJars.CLEAN, OldJars.KEEP);
    private static final List<String> OLD_JARS_CHOICES = List.of("hotwire.settings.old_jars.clean",
            "hotwire.settings.old_jars.keep");
    private static final List<AddPrompt> ADD_PROMPT_ORDER = List.of(AddPrompt.ALWAYS, AddPrompt.WHEN_NEEDED);
    private static final List<String> ADD_PROMPT_CHOICES = List.of("hotwire.settings.add_prompt.always",
            "hotwire.settings.add_prompt.needed");
    private static final List<UpdateChannel> UPDATE_CHANNEL_ORDER = List.of(UpdateChannel.RELEASE, UpdateChannel.BETA,
            UpdateChannel.ALPHA);
    private static final List<String> UPDATE_CHANNEL_CHOICES = List.of("hotwire.settings.update_channel.release",
            "hotwire.settings.update_channel.beta", "hotwire.settings.update_channel.alpha");
    private static final List<String> UPDATE_CHECKS_CHOICES = List.of("hotwire.settings.update_checks.off",
            "hotwire.settings.update_checks.on");
    private static final List<String> DEVELOPER_CHOICES = List.of("hotwire.settings.developer.off",
            "hotwire.settings.developer.on");
    private static final List<NestedJars> NESTED_ORDER = List.of(NestedJars.NONE, NestedJars.ALL, NestedJars.AUTO);
    private static final List<String> NESTED_CHOICES = List.of("hotwire.settings.nested.none",
            "hotwire.settings.nested.all", "hotwire.settings.nested.auto");
    private static final List<AntiCrash> ANTI_CRASH_ORDER = List.of(AntiCrash.OFF, AntiCrash.ON);
    private static final List<String> ANTI_CRASH_CHOICES = List.of("hotwire.settings.anti_crash.off",
            "hotwire.settings.anti_crash.on");
    private static final List<SendProblems> SEND_PROBLEMS_ORDER = List.of(SendProblems.OFF, SendProblems.ON);
    private static final List<String> SEND_PROBLEMS_CHOICES = List.of("hotwire.settings.send_problems.off",
            "hotwire.settings.send_problems.on");
    private static final List<DevReload> DEV_RELOAD_ORDER = List.of(DevReload.OFF, DevReload.ON);
    private static final List<String> DEV_RELOAD_CHOICES = List.of("hotwire.settings.dev_reload.off",
            "hotwire.settings.dev_reload.on");
    private static final List<DevCatch> DEV_CATCH_ORDER = List.of(DevCatch.OFF, DevCatch.ON);
    private static final List<String> DEV_CATCH_CHOICES = List.of("hotwire.settings.dev_catch.off",
            "hotwire.settings.dev_catch.on");
    private static final List<DevLeaks> DEV_LEAKS_ORDER = List.of(DevLeaks.OFF, DevLeaks.ON);
    private static final List<CompareShows> DEV_COMPARE_ORDER = List.of(CompareShows.ALL, CompareShows.TICK,
            CompareShows.FRAMES);
    private static final List<String> DEV_COMPARE_CHOICES = List.of("hotwire.settings.dev_compare.all",
            "hotwire.settings.dev_compare.tick", "hotwire.settings.dev_compare.frames");
    private static final List<DevCopyRows> DEV_COPY_ORDER = List.of(DevCopyRows.OFF, DevCopyRows.ON);
    private static final List<String> DEV_COPY_CHOICES = List.of("hotwire.settings.dev_copy.off",
            "hotwire.settings.dev_copy.on");
    private static final List<DevSizes> DEV_SIZES_ORDER = List.of(DevSizes.OFF, DevSizes.ON);
    private static final List<String> DEV_SIZES_CHOICES = List.of("hotwire.settings.dev_sizes.off",
            "hotwire.settings.dev_sizes.on");
    private static final List<String> DEV_LEAKS_CHOICES = List.of("hotwire.settings.dev_leaks.off",
            "hotwire.settings.dev_leaks.on");
    private static final List<BuildHistory> DEV_HISTORY_ORDER = List.of(BuildHistory.SESSION, BuildHistory.ALWAYS);
    private static final List<String> DEV_HISTORY_CHOICES = List.of("hotwire.settings.dev_history.session",
            "hotwire.settings.dev_history.always");
    private static final List<BuildMark> DEV_MARK_ORDER = List.of(BuildMark.OFF, BuildMark.ON);
    private static final List<String> DEV_MARK_CHOICES = List.of("hotwire.settings.dev_mark.off",
            "hotwire.settings.dev_mark.on");
    private static final List<AutoRollBackMode> DEV_AUTO_BACK_ORDER = List.of(AutoRollBackMode.OFF,
            AutoRollBackMode.ON);
    private static final List<String> DEV_AUTO_BACK_CHOICES = List.of("hotwire.settings.dev_auto_back.off",
            "hotwire.settings.dev_auto_back.on");
    private static final List<BuildLimit> DEV_BUILD_LIMIT_ORDER = List.of(BuildLimit.values());
    private static final List<String> DEV_BUILD_LIMIT_CHOICES = List.of("hotwire.settings.dev_kept.5",
            "hotwire.settings.dev_kept.10", "hotwire.settings.dev_kept.15", "hotwire.settings.dev_kept.20",
            "hotwire.settings.dev_kept.25", "hotwire.settings.dev_kept.every");
    private static final List<ReloadPopups> RELOAD_POPUPS_ORDER = List.of(ReloadPopups.ALL, ReloadPopups.PROBLEMS);
    private static final List<String> RELOAD_POPUPS_CHOICES = List.of("hotwire.settings.reload_popups.all",
            "hotwire.settings.reload_popups.problems");

    @SuppressWarnings("FieldCanBeFinal")
    private static final class SettingsJson {
        int format = FORMAT;
        @Nullable InWorld inWorld = InWorld.AUTO;
        @Nullable OffLasts offLasts = OffLasts.SESSION;
        @Nullable NestedJars nestedJars = NestedJars.AUTO;
        @Nullable PauseGame pauseGame = PauseGame.NO;
        @Nullable KeyAlert keyAlert = KeyAlert.ON;
        @Nullable LeaveProfile leaveProfile = LeaveProfile.STAY;
        @Nullable SwitchSounds sounds = SwitchSounds.ON;
        @Nullable SideBadges sideBadges = SideBadges.ON;
        @Nullable RowSize rowSize = RowSize.LARGE;
        @Nullable UiStyle uiStyle = UiStyle.MODERN_MENU;
        @Nullable ButtonTint buttonTint = ButtonTint.MEDIUM;
        @Nullable MenuBlur menuBlur = MenuBlur.GAME;
        @Nullable Stars stars = Stars.ON;
        @Nullable CardDetails cardDetails = CardDetails.SHOWN;
        @Nullable SwitchStyle switchStyle = SwitchStyle.POWER;
        @Nullable StoreScroll storeScroll = StoreScroll.PAGES;
        @Nullable AutoFill autoFill = AutoFill.ON;
        @Nullable Developer developer = Developer.OFF;
        @Nullable UpdateChecks updateChecks = UpdateChecks.ON;
        @Nullable LiveUpdates liveUpdates = LiveUpdates.ON;
        @Nullable OldJars oldJars = OldJars.CLEAN;
        @Nullable AddPrompt addPrompt = AddPrompt.ALWAYS;
        @Nullable UpdateChannel updateChannel = UpdateChannel.RELEASE;
        @Nullable List<String> ignoredUpdates;
        @Nullable Boolean modsInColumns;
        @Nullable Boolean storeLocal;
        @Nullable AntiCrash antiCrash = AntiCrash.OFF;
        @Nullable SendProblems sendProblems = SendProblems.OFF;
        int sendProblemsAsked;
        @Nullable DevReload devReload = DevReload.ON;
        @Nullable ReloadPopups reloadPopups = ReloadPopups.ALL;
        @Nullable DevCatch devCatch = DevCatch.ON;
        @Nullable DevLeaks devLeaks = DevLeaks.ON;
        @Nullable CompareShows devCompare = CompareShows.ALL;
        @Nullable DevCopyRows devCopy = DevCopyRows.ON;
        @Nullable DevSizes devSizes = DevSizes.ON;
        @Nullable BuildLimit devBuildLimit = BuildLimit.EVERY;
        @Nullable AutoRollBackMode devAutoBack = AutoRollBackMode.ON;
        @Nullable BuildHistory devHistory = BuildHistory.ALWAYS;
        @Nullable BuildMark devMark = BuildMark.OFF;

        @Nullable List<Double> devMarkAt;

        @Nullable List<Double> devWindow;

        @Nullable Integer devScale;

        @Nullable Double devSeeThrough;

        @Nullable String watchedFolder;
        @Nullable String promptAcceptedFor;
        boolean keyCardShown;
        boolean tourSeen;

        int sessionsUnused = Integer.MAX_VALUE;
        @Nullable Boolean shareMods;

        boolean storeNoteRead;
        boolean antiCrashOfferOff;
        boolean choicesMade;
        @Nullable List<String> favorites = List.of();

        @Nullable List<String> searchSetup;

        @Nullable List<String> searchPins;
        @Nullable List<String> storeHidden;
    }

    @SuppressWarnings("NullAway.Init")
    private static final class AnswersJson {
        @Nullable String promptAcceptedFor;
        boolean keyCardShown;
        boolean tourSeen;
        boolean choicesMade;
        @Nullable OffLasts offLasts;
        @Nullable AntiCrash antiCrash;
        int sendProblemsAsked;
        @Nullable SendProblems sendProblems;
    }

    private final JsonFile<SettingsJson> file;
    private final @Nullable JsonFile<AnswersJson> answers;

    private volatile String answersWritten = "";

    private final AtomicReference<@Nullable SettingsJson> toWrite = new AtomicReference<>();
    private volatile Executor writer = Runnable::run;
    private volatile InWorld inWorld;
    private volatile OffLasts offLasts;
    private volatile boolean offsCannotLast;
    private volatile NestedJars nestedJars;
    private volatile PauseGame pauseGame;
    private volatile KeyAlert keyAlert;
    private volatile LeaveProfile leaveProfile;
    private volatile SwitchSounds sounds;
    private volatile SideBadges sideBadges;
    private volatile RowSize rowSize;
    private volatile UiStyle uiStyle;
    private volatile ButtonTint buttonTint;
    private volatile MenuBlur menuBlur;
    private volatile Stars stars;
    private volatile CardDetails cardDetails;
    private volatile SwitchStyle switchStyle;
    private volatile StoreScroll storeScroll;
    private volatile AutoFill autoFill;
    private volatile Developer developer;
    private volatile UpdateChecks updateChecks;
    private volatile LiveUpdates liveUpdates;
    private volatile OldJars oldJars;
    private volatile AddPrompt addPrompt;
    private volatile UpdateChannel updateChannel;

    private volatile List<String> ignoredUpdates = List.of();
    private volatile boolean modsInColumns;

    private volatile boolean storeLocal;
    private volatile AntiCrash antiCrash;
    private volatile SendProblems sendProblems;
    private volatile int sendProblemsAsked;
    private volatile DevReload devReload;
    private volatile ReloadPopups reloadPopups;
    private volatile DevCatch devCatch;
    private volatile DevLeaks devLeaks;
    private volatile CompareShows devCompare;
    private volatile DevCopyRows devCopy;
    private volatile DevSizes devSizes;
    private volatile BuildLimit devBuildLimit;
    private volatile AutoRollBackMode devAutoBack;
    private volatile BuildHistory devHistory;
    private volatile BuildMark devMark;
    private volatile double @Nullable [] devMarkAt;
    private volatile double @Nullable [] devWindow;
    private volatile int devScale;
    private volatile double devSeeThrough;
    private volatile @Nullable String watchedFolder;
    private volatile @Nullable String promptAcceptedFor;
    private volatile boolean keyCardShown;
    private volatile boolean tourSeen;
    private volatile int sessionsUnused;
    private volatile boolean shareMods = true;
    private volatile boolean downloadsWarned;
    private volatile boolean antiCrashOfferOff;
    private volatile boolean choicesMade;
    private final Set<String> favorites = ConcurrentHashMap.newKeySet();
    private volatile List<String> searchSetup = List.of();
    private volatile List<String> searchPins = List.of();
    private volatile List<String> storeHidden = List.of();

    public HotwireSettings(Path path) {
        this(path, null);
    }

    public HotwireSettings(Path path, @Nullable Path shared) {
        this.answers = shared == null ? null : new JsonFile<>(shared, AnswersJson.class, AnswersJson::new);
        this.file = new JsonFile<>(path, SettingsJson.class, SettingsJson::new);
        SettingsJson saved = this.file.load();
        if (saved.format > FORMAT) {
            LOGGER.warn("[Hotwire] settings.json is from a newer Hotwire (format {}); what this one knows is read",
                    saved.format);
        }
        this.inWorld = checkKnown(saved.inWorld, InWorld.AUTO, "inWorld");
        this.offLasts = checkKnown(saved.offLasts, OffLasts.SESSION, "offLasts");
        this.nestedJars = checkKnown(saved.nestedJars, NestedJars.AUTO, "nestedJars");
        this.pauseGame = checkKnown(saved.pauseGame, PauseGame.NO, "pauseGame");
        this.keyAlert = checkKnown(saved.keyAlert, KeyAlert.ON, "keyAlert");
        this.leaveProfile = checkKnown(saved.leaveProfile, LeaveProfile.STAY, "leaveProfile");
        this.sounds = checkKnown(saved.sounds, SwitchSounds.ON, "sounds");
        this.sideBadges = checkKnown(saved.sideBadges, SideBadges.ON, "sideBadges");
        this.rowSize = checkKnown(saved.rowSize, RowSize.LARGE, "rowSize");
        this.uiStyle = checkKnown(saved.uiStyle, UiStyle.MODERN_MENU, "uiStyle");
        Palette.use(this.uiStyle == UiStyle.MODERN_MENU);
        this.buttonTint = checkKnown(saved.buttonTint, ButtonTint.MEDIUM, "buttonTint");
        Palette.useTint(this.buttonTint.strength);
        this.menuBlur = checkKnown(saved.menuBlur, MenuBlur.GAME, "menuBlur");
        this.stars = checkKnown(saved.stars, Stars.ON, "stars");
        Palette.useStars(this.stars == Stars.ON);
        this.cardDetails = checkKnown(saved.cardDetails, CardDetails.SHOWN, "cardDetails");
        this.switchStyle = checkKnown(saved.switchStyle, SwitchStyle.POWER, "switchStyle");
        Palette.useSliders(this.switchStyle == SwitchStyle.SLIDER);
        this.storeScroll = checkKnown(saved.storeScroll, StoreScroll.PAGES, "storeScroll");
        this.autoFill = saved.format < AUTO_FILL_ON_FROM ? AutoFill.ON
                : checkKnown(saved.autoFill, AutoFill.ON, "autoFill");
        this.developer = checkKnown(saved.developer, Developer.OFF, "developer");
        this.updateChecks = checkKnown(saved.updateChecks, UpdateChecks.ON, "updateChecks");
        this.liveUpdates = checkKnown(saved.liveUpdates, LiveUpdates.ON, "liveUpdates");
        this.oldJars = checkKnown(saved.oldJars, OldJars.CLEAN, "oldJars");
        this.addPrompt = checkKnown(saved.addPrompt, AddPrompt.ALWAYS, "addPrompt");
        this.updateChannel = checkKnown(saved.updateChannel, UpdateChannel.RELEASE, "updateChannel");
        this.modsInColumns = Boolean.TRUE.equals(saved.modsInColumns);
        this.storeLocal = Boolean.TRUE.equals(saved.storeLocal);
        if (saved.ignoredUpdates != null) {
            this.ignoredUpdates = saved.ignoredUpdates.stream().filter(Objects::nonNull).toList();
        }

        this.antiCrash = saved.antiCrash == null ? AntiCrash.OFF : saved.antiCrash;
        this.sendProblems = saved.sendProblems == null ? SendProblems.OFF : saved.sendProblems;
        this.sendProblemsAsked = saved.sendProblemsAsked;
        this.devReload = saved.devReload == null ? DevReload.ON : saved.devReload;
        this.reloadPopups = saved.reloadPopups == null ? ReloadPopups.ALL : saved.reloadPopups;
        this.devCatch = saved.devCatch == null ? DevCatch.ON : saved.devCatch;
        this.devLeaks = saved.devLeaks == null ? DevLeaks.ON : saved.devLeaks;
        this.devCompare = saved.devCompare == null ? CompareShows.ALL : saved.devCompare;
        this.devCopy = saved.devCopy == null ? DevCopyRows.ON : saved.devCopy;
        this.devSizes = saved.devSizes == null ? DevSizes.ON : saved.devSizes;
        this.devBuildLimit = saved.devBuildLimit == null ? BuildLimit.EVERY : saved.devBuildLimit;
        this.devAutoBack = saved.devAutoBack == null ? AutoRollBackMode.ON : saved.devAutoBack;
        this.devHistory = saved.devHistory == null ? BuildHistory.ALWAYS : saved.devHistory;
        this.devMark = saved.devMark == null ? BuildMark.OFF : saved.devMark;
        this.watchedFolder = saved.watchedFolder;
        this.devMarkAt = saved.devMarkAt == null || saved.devMarkAt.size() != 2 || saved.devMarkAt.contains(null) ? null
                : saved.devMarkAt.stream().mapToDouble(Double::doubleValue).toArray();
        this.devWindow = saved.devWindow == null || saved.devWindow.size() != 5 || saved.devWindow.contains(null)
                ? null
                : saved.devWindow.stream().mapToDouble(Double::doubleValue).toArray();
        this.promptAcceptedFor = saved.promptAcceptedFor;
        this.devScale = saved.devScale == null ? 0 : Math.max(0, saved.devScale);
        this.devSeeThrough = saved.devSeeThrough == null ? 0 : Math.clamp(saved.devSeeThrough, 0, 1);
        this.keyCardShown = saved.keyCardShown;
        this.tourSeen = saved.tourSeen;
        this.sessionsUnused = saved.sessionsUnused;
        this.shareMods = saved.shareMods == null || saved.shareMods;
        this.downloadsWarned = saved.storeNoteRead;
        this.antiCrashOfferOff = saved.antiCrashOfferOff;
        this.choicesMade = saved.choicesMade;
        this.takeAnswers();
        if (saved.favorites != null) {
            saved.favorites.stream().filter(Objects::nonNull).forEach(this.favorites::add);
        }
        if (saved.storeHidden != null) {
            this.storeHidden = saved.storeHidden.stream().filter(Objects::nonNull).toList();
        }
        if (saved.searchPins != null) {
            this.searchPins = saved.searchPins.stream().filter(Objects::nonNull).toList();
        }
        if (saved.searchSetup != null) {
            this.searchSetup = saved.searchSetup.stream().filter(Objects::nonNull).toList();
        }
    }

    private static <E extends Enum<E>> E checkKnown(@Nullable E value, E fallback, String name) {
        if (value == null) {
            LOGGER.warn("[Hotwire] settings.json has no known {}; it is {}", name, fallback);
            return fallback;
        }
        return value;
    }

    public InWorld getInWorld() {
        return this.inWorld;
    }

    public OffLasts getOffLasts() {
        return this.offsCannotLast ? OffLasts.SESSION : this.offLasts;
    }

    public void setOffsCannotLast() {
        this.offsCannotLast = true;
    }

    public NestedJars getNestedJars() {
        return this.nestedJars;
    }

    public boolean isPausing() {
        return this.pauseGame == PauseGame.YES;
    }

    public boolean isKeyAlertOn() {
        return this.keyAlert == KeyAlert.ON;
    }

    public boolean isProfileLeft() {
        return this.leaveProfile == LeaveProfile.BACK;
    }

    public boolean isSoundOn() {
        return this.sounds == SwitchSounds.ON;
    }

    public boolean isModsInColumns() {
        return this.modsInColumns;
    }

    public void setModsInColumns(boolean inColumns) {
        if (inColumns != this.modsInColumns) {
            this.modsInColumns = inColumns;
            this.save();
        }
    }

    public int findMenuBlur(int game) {
        return this.menuBlur == MenuBlur.GAME ? game : this.menuBlur.radius;
    }

    public boolean isSmallRows() {
        return this.rowSize == RowSize.SMALL;
    }

    public boolean isDetailsOnHover() {
        return this.cardDetails == CardDetails.ON_HOVER;
    }

    public boolean isStoreEndless() {
        return this.storeScroll == StoreScroll.ENDLESS;
    }

    public boolean isSideBadgesOn() {
        return this.sideBadges == SideBadges.ON;
    }

    public boolean isAutoFillOn() {
        return this.autoFill == AutoFill.ON;
    }

    public boolean isRebuildEverySwitch(boolean inSetup) {
        return inSetup && this.developer == Developer.ON;
    }

    public boolean isAntiCrashOn() {
        return this.antiCrash == AntiCrash.ON;
    }

    public boolean isSendProblemsOn() {
        return this.sendProblems == SendProblems.ON;
    }

    public boolean isSendProblemsAsked(int wording) {
        return this.sendProblemsAsked >= wording;
    }

    public void answerSendProblems(int wording, boolean yes) {
        this.sendProblemsAsked = wording;
        this.choose(SEND_PROBLEMS, SEND_PROBLEMS_ORDER.indexOf(yes ? SendProblems.ON : SendProblems.OFF));
        this.save();
    }

    public boolean isDevReloadOn(boolean inSetup) {
        return inSetup && this.devReload == DevReload.ON;
    }

    public boolean isDevCatchOn(boolean inSetup) {
        return inSetup && this.devCatch == DevCatch.ON;
    }

    public double @Nullable [] getDevWindow() {
        double[] at = this.devWindow;
        return at == null ? null : at.clone();
    }

    public void setDevWindow(double[] at) {
        this.devWindow = at.clone();
        this.save();
    }

    public @Nullable Path getWatchedFolder() {
        String folder = this.watchedFolder;
        try {
            return folder == null || folder.isBlank() ? null : Path.of(folder);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    public void setWatchedFolder(@Nullable Path folder) {
        this.watchedFolder = folder == null ? null : folder.toAbsolutePath().normalize().toString();
        this.save();
    }

    public int getDevScale() {
        return this.devScale;
    }

    public void setDevScale(int scale) {
        this.devScale = Math.max(0, scale);
        this.save();
    }

    public double getDevSeeThrough() {
        return this.devSeeThrough;
    }

    public void setDevSeeThrough(double part) {
        this.devSeeThrough = Math.clamp(part, 0, 1);
        this.save();
    }

    public boolean isAutoRollBackOn() {
        return this.devAutoBack == AutoRollBackMode.ON;
    }

    public boolean isHistorySaved() {
        return this.devHistory == BuildHistory.ALWAYS;
    }

    public boolean isBuildMarkOn() {
        return this.devMark == BuildMark.ON;
    }

    public double @Nullable [] getBuildMarkAt() {
        double[] at = this.devMarkAt;
        return at == null ? null : at.clone();
    }

    public void setBuildMarkAt(double x, double y) {
        this.devMarkAt = new double[] {Math.clamp(x, 0, 1), Math.clamp(y, 0, 1)};
        this.save();
    }

    public int getSavedBuilds() {
        return this.devBuildLimit.getCount();
    }

    public boolean isCompareTickShown() {
        return this.devCompare != CompareShows.FRAMES;
    }

    public boolean isCompareMemoryShown() {
        return this.devCompare == CompareShows.ALL;
    }

    public boolean isCopyRowsShown() {
        return this.devCopy == DevCopyRows.ON;
    }

    public boolean isSizesShown() {
        return this.devSizes == DevSizes.ON;
    }

    public boolean isDevLeaksOn(boolean inSetup) {
        return inSetup && this.devLeaks == DevLeaks.ON;
    }

    public boolean isEveryReloadShown() {
        return this.reloadPopups == ReloadPopups.ALL;
    }

    public boolean isAddAsked() {
        return this.addPrompt == AddPrompt.ALWAYS;
    }

    public boolean isUpdateCheckOn() {
        return this.updateChecks == UpdateChecks.ON;
    }

    public boolean isLiveUpdateOn() {
        return this.liveUpdates == LiveUpdates.ON;
    }

    public void setLiveUpdates(boolean on) {
        LiveUpdates live = on ? LiveUpdates.ON : LiveUpdates.OFF;
        if (live != this.liveUpdates) {
            this.liveUpdates = live;
            this.save();
        }
    }

    public boolean isOldJarsKept() {
        return this.oldJars == OldJars.KEEP;
    }

    public boolean isPromptAccepted(String major) {
        return major.equals(this.promptAcceptedFor);
    }

    public boolean isFavorite(String id) {
        return this.favorites.contains(id);
    }

    public void setFavorite(String id, boolean favorite) {
        if (favorite ? this.favorites.add(id) : this.favorites.remove(id)) {
            this.save();
        }
    }

    public List<String> getSearchPins() {
        return this.searchPins;
    }

    public UpdateChannel getUpdateChannel() {
        return this.updateChannel;
    }

    public List<String> getIgnoredUpdates() {
        return this.ignoredUpdates;
    }

    public void setIgnoredUpdates(List<String> ignored) {
        if (!ignored.equals(this.ignoredUpdates)) {
            this.ignoredUpdates = List.copyOf(ignored);
            this.save();
        }
    }

    public boolean isStoreLocal() {
        return this.storeLocal;
    }

    public void setStoreLocal(boolean local) {
        if (local != this.storeLocal) {
            this.storeLocal = local;
            this.save();
        }
    }

    public List<String> getStoreHidden() {
        return this.storeHidden;
    }

    public void setStoreHidden(List<String> categories) {
        if (!categories.equals(this.storeHidden)) {
            this.storeHidden = List.copyOf(categories);
            this.save();
        }
    }

    public void setSearchPins(List<String> ids) {
        if (!ids.equals(this.searchPins)) {
            this.searchPins = List.copyOf(ids);
            this.save();
        }
    }

    public List<String> getSearchSetup() {
        return this.searchSetup;
    }

    public void setSearchSetup(List<String> ids) {
        if (!ids.equals(this.searchSetup)) {
            this.searchSetup = List.copyOf(ids);
            this.save();
        }
    }

    public boolean isKeyCardShown() {
        return this.keyCardShown;
    }

    public void markKeyCardShown() {
        this.keyCardShown = true;
        this.save();
    }

    public void markOnboardingSeen() {
        if (this.tourSeen && this.choicesMade && this.keyCardShown) {
            return;
        }
        this.tourSeen = true;
        this.choicesMade = true;
        this.keyCardShown = true;
        this.save();
    }

    public boolean isSharingMods() {
        return this.shareMods;
    }

    public void setSharingMods(boolean share) {
        if (share != this.shareMods) {
            this.shareMods = share;
            this.save();
        }
    }

    public boolean isTourSeen() {
        return this.tourSeen;
    }

    public void markTourSeen() {
        this.tourSeen = true;
        this.save();
    }

    private volatile @Nullable Thread sessionSave;

    void awaitSessionSaved() throws InterruptedException {
        Thread saving = this.sessionSave;
        if (saving != null) {
            saving.join();
        }
    }

    public int countSession(int most) {
        int before = this.sessionsUnused;
        if (before < most) {
            this.sessionsUnused = before + 1;

            this.sessionSave = Thread.ofPlatform().daemon().name("hotwire-settings-save").start(this::save);
        }
        return before;
    }

    public int getSessionsUnused() {
        return this.sessionsUnused;
    }

    public void markUsed() {
        if (this.sessionsUnused != 0) {
            this.sessionsUnused = 0;
            this.save();
        }
    }

    public boolean isDownloadsWarned() {
        return this.downloadsWarned;
    }

    public void markDownloadsWarned() {
        this.downloadsWarned = true;
        this.save();
    }

    public boolean isChoicesMade() {
        return this.choicesMade;
    }

    public void markChoicesMade() {
        this.choicesMade = true;
        this.save();
    }

    public boolean isAntiCrashOfferOff() {
        return this.antiCrashOfferOff;
    }

    public void stopAntiCrashOffer() {
        this.antiCrashOfferOff = true;
        this.save();
    }

    public void turnOnAntiCrash() {
        this.choose(ANTI_CRASH, ANTI_CRASH_ORDER.indexOf(AntiCrash.ON));
    }

    public void acceptPrompt(String major) {
        this.promptAcceptedFor = major;
        this.save();
    }

    public List<SettingsSection> getSections(DevSetup dev) {
        SettingsSection problems = new SettingsSection(Lang.get("hotwire.settings.section.send_problems"), List.of(
                makeOption(SEND_PROBLEMS, "hotwire.settings.send_problems", SEND_PROBLEMS_CHOICES,
                        SEND_PROBLEMS_ORDER, this.sendProblems)));
        List<SettingsSection> all = List.of(new SettingsSection(Lang.get("hotwire.settings.section.general"), List.of(
                        makeOption(PAUSE_GAME, "hotwire.settings.pause", PAUSE_CHOICES, PAUSE_ORDER, this.pauseGame),
                        makeOption(KEY_ALERT, "hotwire.settings.key_alert", KEY_ALERT_CHOICES, KEY_ALERT_ORDER,
                                this.keyAlert),
                        makeOption(LEAVE_PROFILE, "hotwire.settings.leave_profile", LEAVE_PROFILE_CHOICES,
                                LEAVE_PROFILE_ORDER, this.leaveProfile),
                        makeOption(SOUNDS, "hotwire.settings.sounds", SOUNDS_CHOICES, SOUNDS_ORDER,
                                this.sounds),
                        makeOption(STORE_SCROLL, "hotwire.settings.store_scroll", STORE_SCROLL_CHOICES,
                                STORE_SCROLL_ORDER, this.storeScroll))),
                new SettingsSection(Lang.get("hotwire.settings.section.visual"), List.of(
                        makeOption(SIDE_BADGES, "hotwire.settings.side_badges", SIDE_BADGES_CHOICES,
                                SIDE_BADGES_ORDER, this.sideBadges),
                        makeOption(ROW_SIZE, "hotwire.settings.row_size", ROW_SIZE_CHOICES, ROW_SIZE_ORDER,
                                this.rowSize),
                        makeOption(CARD_DETAILS, "hotwire.settings.card_details", CARD_DETAILS_CHOICES,
                                CARD_DETAILS_ORDER, this.cardDetails),
                        makeOption(SWITCH_STYLE, "hotwire.settings.switch_style", SWITCH_STYLE_CHOICES,
                                SWITCH_STYLE_ORDER, this.switchStyle),
                        makeOption(UI_STYLE, "hotwire.settings.ui_style", UI_STYLE_CHOICES, UI_STYLE_ORDER,
                                this.uiStyle),

                        new SettingOption(BUTTON_TINT, Lang.get("hotwire.settings.button_tint"),
                                read(BUTTON_TINT_CHOICES), BUTTON_TINT_ORDER.indexOf(this.buttonTint),
                                this.uiStyle == UiStyle.MODERN_MENU),
                        makeOption(STARS, "hotwire.settings.stars", STARS_CHOICES, STARS_ORDER, this.stars),
                        makeOption(MENU_BLUR, "hotwire.settings.menu_blur", MENU_BLUR_CHOICES, MENU_BLUR_ORDER,
                                this.menuBlur))),
                new SettingsSection(Lang.get("hotwire.settings.section.switching"), List.of(
                        makeOption(ADD_PROMPT, "hotwire.settings.add_prompt", ADD_PROMPT_CHOICES, ADD_PROMPT_ORDER,
                                this.addPrompt),
                        this.offsCannotLast ? new SettingOption(OFF_LASTS, Lang.get("hotwire.settings.off_lasts"),
                                List.of(new SettingOption.Choice(Lang.get("hotwire.settings.off_lasts.session"),
                                        Lang.get("hotwire.settings.off_lasts.locked.note"))), 0)
                                : makeOption(OFF_LASTS, "hotwire.settings.off_lasts", OFF_LASTS_CHOICES,
                                        OFF_LASTS_ORDER, this.offLasts),
                        makeOption(IN_WORLD, "hotwire.settings.in_world", IN_WORLD_CHOICES, IN_WORLD_ORDER,
                                this.inWorld),
                        makeOption(NESTED_JARS, "hotwire.settings.nested", NESTED_CHOICES, NESTED_ORDER,
                                this.nestedJars))),
                new SettingsSection(Lang.get("hotwire.settings.section.anti_crash"), List.of(
                        makeOption(ANTI_CRASH, "hotwire.settings.anti_crash", ANTI_CRASH_CHOICES, ANTI_CRASH_ORDER,
                                this.antiCrash))),
                problems,
                new SettingsSection(Lang.get("hotwire.settings.section.updates"), List.of(
                        makeOption(UPDATE_CHECKS, "hotwire.settings.update_checks", UPDATE_CHECKS_CHOICES,
                                UPDATE_CHECKS_ORDER, this.updateChecks),
                        makeOption(LIVE_UPDATES, "hotwire.settings.live_updates", LIVE_UPDATES_CHOICES,
                                LIVE_UPDATES_ORDER, this.liveUpdates),
                        makeOption(UPDATE_CHANNEL, "hotwire.settings.update_channel", UPDATE_CHANNEL_CHOICES,
                                UPDATE_CHANNEL_ORDER, this.updateChannel),
                        makeOption(OLD_JARS, "hotwire.settings.old_jars", OLD_JARS_CHOICES, OLD_JARS_ORDER,
                                this.oldJars),
                        makeOption(AUTO_FILL, "hotwire.settings.auto_fill", AUTO_FILL_CHOICES, AUTO_FILL_ORDER,
                                this.autoFill))),
                this.findDeveloperSection(dev));
        return ProblemSender.isOffered() ? all : all.stream().filter(section -> !section.equals(problems)).toList();
    }

    private SettingsSection findDeveloperSection(DevSetup dev) {
        Path watched = this.getWatchedFolder();

        String shown = watched == null ? Lang.get("hotwire.settings.watched.pick")
                : watched.getNameCount() < 2 ? watched.toString()
                : watched.subpath(watched.getNameCount() - 2, watched.getNameCount()).toString();
        SettingOption folder = new SettingOption(WATCHED_FOLDER, Lang.get("hotwire.settings.watched"), List.of(
                new SettingOption.Choice(Lang.get("hotwire.settings.watched.off"),
                        Lang.get("hotwire.settings.watched.off.note")),
                new SettingOption.Choice(shown, Lang.get("hotwire.settings.watched.pick.note"))),
                watched == null ? 0 : 1);
        List<SettingOption> options = Stream.concat(Stream.of(folder), Stream.of(
                makeOption(DEV_RELOAD, "hotwire.settings.dev_reload", DEV_RELOAD_CHOICES, DEV_RELOAD_ORDER,
                        this.devReload),
                makeOption(DEV_CATCH, "hotwire.settings.dev_catch", DEV_CATCH_CHOICES, DEV_CATCH_ORDER, this.devCatch),
                makeOption(DEV_LEAKS, "hotwire.settings.dev_leaks", DEV_LEAKS_CHOICES, DEV_LEAKS_ORDER, this.devLeaks),
                makeOption(DEV_COMPARE, "hotwire.settings.dev_compare", DEV_COMPARE_CHOICES, DEV_COMPARE_ORDER,
                        this.devCompare),
                makeOption(DEV_COPY, "hotwire.settings.dev_copy", DEV_COPY_CHOICES, DEV_COPY_ORDER, this.devCopy),
                makeOption(DEV_SIZES, "hotwire.settings.dev_sizes", DEV_SIZES_CHOICES, DEV_SIZES_ORDER, this.devSizes),
                makeOption(DEV_BUILD_LIMIT, "hotwire.settings.dev_kept", DEV_BUILD_LIMIT_CHOICES, DEV_BUILD_LIMIT_ORDER,
                        this.devBuildLimit),
                makeOption(DEV_AUTO_BACK, "hotwire.settings.dev_auto_back", DEV_AUTO_BACK_CHOICES, DEV_AUTO_BACK_ORDER,
                        this.devAutoBack),
                makeOption(DEV_HISTORY, "hotwire.settings.dev_history", DEV_HISTORY_CHOICES, DEV_HISTORY_ORDER,
                        this.devHistory),
                makeOption(DEV_MARK, "hotwire.settings.dev_mark", DEV_MARK_CHOICES, DEV_MARK_ORDER, this.devMark),
                makeOption(RELOAD_POPUPS, "hotwire.settings.reload_popups", RELOAD_POPUPS_CHOICES, RELOAD_POPUPS_ORDER,
                        this.reloadPopups),
                makeOption(DEVELOPER, "hotwire.settings.developer", DEVELOPER_CHOICES, DEVELOPER_ORDER,
                        this.developer)).map(option -> dev.inSetup() ? option : new SettingOption(option.id(),
                                option.label(), option.choices(), option.chosen(), false))).toList();
        String title = Lang.get("hotwire.settings.section.developer");
        if (!dev.inSetup()) {
            return new SettingsSection(title, Lang.get("hotwire.settings.developer.not_setup"),
                    SettingsSection.Tone.PLAIN, true, options);
        }
        return switch (dev.jvm()) {
            case FULL -> new SettingsSection(title, Lang.get("hotwire.settings.developer.full"),
                    SettingsSection.Tone.GOOD, true, options);
            case JETBRAINS_WITHOUT_FLAG -> new SettingsSection(title, Lang.get("hotwire.settings.developer.no_flag"),
                    SettingsSection.Tone.WARN, true, options);
            case OTHER -> new SettingsSection(title, Lang.get("hotwire.settings.developer.other_java"),
                    SettingsSection.Tone.WARN, true, options);
        };
    }

    private static <E> SettingOption makeOption(String id, String label, List<String> choices, List<E> order, E now) {
        return new SettingOption(id, Lang.get(label), read(choices), order.indexOf(now));
    }

    private static List<SettingOption.Choice> read(List<String> keys) {
        return keys.stream().map(choice -> new SettingOption.Choice(Lang.get(choice), Lang.get(choice + ".note")))
                .toList();
    }

    public void choose(String option, int choice) {
        InWorld world = IN_WORLD.equals(option) ? pick(IN_WORLD_ORDER, choice, this.inWorld) : this.inWorld;
        OffLasts lasts = OFF_LASTS.equals(option) && !this.offsCannotLast
                ? pick(OFF_LASTS_ORDER, choice, this.offLasts) : this.offLasts;
        NestedJars nested = NESTED_JARS.equals(option) ? pick(NESTED_ORDER, choice, this.nestedJars) : this.nestedJars;
        PauseGame pause = PAUSE_GAME.equals(option) ? pick(PAUSE_ORDER, choice, this.pauseGame) : this.pauseGame;
        KeyAlert alert = KEY_ALERT.equals(option) ? pick(KEY_ALERT_ORDER, choice, this.keyAlert) : this.keyAlert;
        LeaveProfile leave = LEAVE_PROFILE.equals(option) ? pick(LEAVE_PROFILE_ORDER, choice, this.leaveProfile)
                : this.leaveProfile;
        SwitchSounds heard = SOUNDS.equals(option) ? pick(SOUNDS_ORDER, choice, this.sounds) : this.sounds;
        MenuBlur blur = MENU_BLUR.equals(option) ? pick(MENU_BLUR_ORDER, choice, this.menuBlur) : this.menuBlur;
        Stars shown = STARS.equals(option) ? pick(STARS_ORDER, choice, this.stars) : this.stars;
        RowSize size = ROW_SIZE.equals(option) ? pick(ROW_SIZE_ORDER, choice, this.rowSize) : this.rowSize;
        CardDetails details = CARD_DETAILS.equals(option) ? pick(CARD_DETAILS_ORDER, choice, this.cardDetails)
                : this.cardDetails;
        SwitchStyle switches = SWITCH_STYLE.equals(option)
                ? pick(SWITCH_STYLE_ORDER, choice, this.switchStyle) : this.switchStyle;
        StoreScroll paging = STORE_SCROLL.equals(option) ? pick(STORE_SCROLL_ORDER, choice, this.storeScroll)
                : this.storeScroll;
        UiStyle style = UI_STYLE.equals(option) ? pick(UI_STYLE_ORDER, choice, this.uiStyle) : this.uiStyle;
        ButtonTint tint = BUTTON_TINT.equals(option) ? pick(BUTTON_TINT_ORDER, choice, this.buttonTint)
                : this.buttonTint;
        SideBadges sides = SIDE_BADGES.equals(option) ? pick(SIDE_BADGES_ORDER, choice, this.sideBadges)
                : this.sideBadges;
        AutoFill fill = AUTO_FILL.equals(option) ? pick(AUTO_FILL_ORDER, choice, this.autoFill) : this.autoFill;
        Developer dev = DEVELOPER.equals(option) ? pick(DEVELOPER_ORDER, choice, this.developer) : this.developer;
        AddPrompt asks = ADD_PROMPT.equals(option) ? pick(ADD_PROMPT_ORDER, choice, this.addPrompt) : this.addPrompt;
        OldJars old = OLD_JARS.equals(option) ? pick(OLD_JARS_ORDER, choice, this.oldJars) : this.oldJars;
        UpdateChecks checks = UPDATE_CHECKS.equals(option) ? pick(UPDATE_CHECKS_ORDER, choice, this.updateChecks)
                : this.updateChecks;
        LiveUpdates live = LIVE_UPDATES.equals(option) ? pick(LIVE_UPDATES_ORDER, choice, this.liveUpdates)
                : this.liveUpdates;
        UpdateChannel channel = UPDATE_CHANNEL.equals(option) ? pick(UPDATE_CHANNEL_ORDER, choice,
                this.updateChannel) : this.updateChannel;
        AntiCrash crash = ANTI_CRASH.equals(option) ? pick(ANTI_CRASH_ORDER, choice, this.antiCrash) : this.antiCrash;
        SendProblems sends = SEND_PROBLEMS.equals(option) ? pick(SEND_PROBLEMS_ORDER, choice, this.sendProblems)
                : this.sendProblems;
        DevReload reload = DEV_RELOAD.equals(option) ? pick(DEV_RELOAD_ORDER, choice, this.devReload) : this.devReload;
        ReloadPopups popups = RELOAD_POPUPS.equals(option) ? pick(RELOAD_POPUPS_ORDER, choice, this.reloadPopups)
                : this.reloadPopups;
        DevCatch caught = DEV_CATCH.equals(option) ? pick(DEV_CATCH_ORDER, choice, this.devCatch) : this.devCatch;
        DevLeaks leaks = DEV_LEAKS.equals(option) ? pick(DEV_LEAKS_ORDER, choice, this.devLeaks) : this.devLeaks;
        CompareShows compare = DEV_COMPARE.equals(option) ? pick(DEV_COMPARE_ORDER, choice, this.devCompare)
                : this.devCompare;
        DevCopyRows copy = DEV_COPY.equals(option) ? pick(DEV_COPY_ORDER, choice, this.devCopy) : this.devCopy;
        DevSizes sizes = DEV_SIZES.equals(option) ? pick(DEV_SIZES_ORDER, choice, this.devSizes) : this.devSizes;
        BuildLimit limit = DEV_BUILD_LIMIT.equals(option) ? pick(DEV_BUILD_LIMIT_ORDER, choice, this.devBuildLimit)
                : this.devBuildLimit;
        AutoRollBackMode autoBack = DEV_AUTO_BACK.equals(option) ? pick(DEV_AUTO_BACK_ORDER, choice, this.devAutoBack)
                : this.devAutoBack;
        BuildHistory history = DEV_HISTORY.equals(option) ? pick(DEV_HISTORY_ORDER, choice, this.devHistory)
                : this.devHistory;
        BuildMark mark = DEV_MARK.equals(option) ? pick(DEV_MARK_ORDER, choice, this.devMark) : this.devMark;
        if (world == this.inWorld && nested == this.nestedJars && lasts == this.offLasts && pause == this.pauseGame
                && alert == this.keyAlert && leave == this.leaveProfile
                && heard == this.sounds && sides == this.sideBadges && blur == this.menuBlur
                && size == this.rowSize && details == this.cardDetails && switches == this.switchStyle
                && paging == this.storeScroll
                && style == this.uiStyle && tint == this.buttonTint && shown == this.stars
                && fill == this.autoFill && dev == this.developer
                && asks == this.addPrompt
                && old == this.oldJars
                && checks == this.updateChecks && live == this.liveUpdates && channel == this.updateChannel
                && crash == this.antiCrash
                && sends == this.sendProblems
                && reload == this.devReload
                && popups == this.reloadPopups && caught == this.devCatch && leaks == this.devLeaks
                && limit == this.devBuildLimit && autoBack == this.devAutoBack && history == this.devHistory
                && mark == this.devMark && compare == this.devCompare && copy == this.devCopy
                && sizes == this.devSizes) {
            return;
        }
        this.devLeaks = leaks;
        this.updateChannel = channel;
        this.devCompare = compare;
        this.devCopy = copy;
        this.devSizes = sizes;
        this.devBuildLimit = limit;
        this.devAutoBack = autoBack;
        this.devHistory = history;
        this.devMark = mark;
        this.devCatch = caught;
        this.antiCrash = crash;
        this.sendProblems = sends;
        this.devReload = reload;
        this.reloadPopups = popups;
        this.updateChecks = checks;
        this.liveUpdates = live;
        this.oldJars = old;
        this.addPrompt = asks;
        this.developer = dev;
        this.autoFill = fill;
        this.pauseGame = pause;
        this.keyAlert = alert;
        this.leaveProfile = leave;
        this.sounds = heard;
        this.sideBadges = sides;
        this.rowSize = size;
        this.cardDetails = details;
        this.switchStyle = switches;
        Palette.useSliders(switches == SwitchStyle.SLIDER);
        this.storeScroll = paging;
        this.uiStyle = style;
        Palette.use(style == UiStyle.MODERN_MENU);
        this.buttonTint = tint;
        Palette.useTint(tint.strength);
        this.menuBlur = blur;
        this.stars = shown;
        Palette.useStars(shown == Stars.ON);
        this.inWorld = world;
        this.offLasts = lasts;
        this.nestedJars = nested;
        this.save();
    }

    private void takeAnswers() {
        if (this.answers == null) {
            return;
        }
        AnswersJson given;
        try {
            given = this.answers.load();
        } catch (RuntimeException e) {
            return;
        }
        if (this.promptAcceptedFor == null) {
            this.promptAcceptedFor = given.promptAcceptedFor;
        }
        this.keyCardShown |= given.keyCardShown;
        this.tourSeen |= given.tourSeen;
        if (!this.choicesMade && given.choicesMade) {
            this.choicesMade = true;
            this.offLasts = given.offLasts == null ? this.offLasts : given.offLasts;
            this.antiCrash = given.antiCrash == null ? this.antiCrash : given.antiCrash;
        }
        if (given.sendProblemsAsked > this.sendProblemsAsked) {
            this.sendProblemsAsked = given.sendProblemsAsked;
            this.sendProblems = given.sendProblems == null ? SendProblems.OFF : given.sendProblems;
        }
        this.answersWritten = this.writeAnswers();
    }

    private String writeAnswers() {
        return this.promptAcceptedFor + " " + this.keyCardShown + this.tourSeen + this.choicesMade + this.offLasts
                + this.antiCrash + this.sendProblemsAsked + this.sendProblems;
    }

    private void saveAnswers() {
        String now = this.writeAnswers();
        if (this.answers == null || now.equals(this.answersWritten)) {
            return;
        }
        AnswersJson given = new AnswersJson();
        given.promptAcceptedFor = this.promptAcceptedFor;
        given.keyCardShown = this.keyCardShown;
        given.tourSeen = this.tourSeen;
        given.choicesMade = this.choicesMade;
        given.offLasts = this.offLasts;
        given.antiCrash = this.antiCrash;
        given.sendProblemsAsked = this.sendProblemsAsked;
        given.sendProblems = this.sendProblems;
        try {
            this.answers.save(given);
            this.answersWritten = now;
        } catch (IOException | RuntimeException e) {
        }
    }

    public void writeWith(Executor writer) {
        this.writer = writer;
    }

    public void finishWriting() {
        this.writer = Runnable::run;
        this.write();
    }

    private synchronized void save() {
        SettingsJson saved = new SettingsJson();
        saved.inWorld = this.inWorld;
        saved.offLasts = this.offLasts;
        saved.nestedJars = this.nestedJars;
        saved.pauseGame = this.pauseGame;
        saved.keyAlert = this.keyAlert;
        saved.leaveProfile = this.leaveProfile;
        saved.sounds = this.sounds;
        saved.sideBadges = this.sideBadges;
        saved.rowSize = this.rowSize;
        saved.uiStyle = this.uiStyle;
        saved.buttonTint = this.buttonTint;
        saved.menuBlur = this.menuBlur;
        saved.stars = this.stars;
        saved.cardDetails = this.cardDetails;
        saved.switchStyle = this.switchStyle;
        saved.storeScroll = this.storeScroll;
        saved.autoFill = this.autoFill;
        saved.developer = this.developer;
        saved.updateChecks = this.updateChecks;
        saved.liveUpdates = this.liveUpdates;
        saved.oldJars = this.oldJars;
        saved.addPrompt = this.addPrompt;
        saved.updateChannel = this.updateChannel;
        saved.antiCrash = this.antiCrash;
        saved.sendProblems = this.sendProblems;
        saved.sendProblemsAsked = this.sendProblemsAsked;
        saved.devReload = this.devReload;
        saved.reloadPopups = this.reloadPopups;
        saved.devCatch = this.devCatch;
        saved.devLeaks = this.devLeaks;
        saved.devCompare = this.devCompare;
        saved.devCopy = this.devCopy;
        saved.devSizes = this.devSizes;
        saved.devBuildLimit = this.devBuildLimit;
        saved.devAutoBack = this.devAutoBack;
        saved.devHistory = this.devHistory;
        saved.devMark = this.devMark;
        saved.watchedFolder = this.watchedFolder;
        double[] markAt = this.devMarkAt;
        saved.devMarkAt = markAt == null ? null : Arrays.stream(markAt).boxed().toList();
        double[] window = this.devWindow;
        saved.devWindow = window == null ? null : Arrays.stream(window).boxed().toList();
        saved.devScale = this.devScale == 0 ? null : this.devScale;
        saved.devSeeThrough = this.devSeeThrough == 0 ? null : this.devSeeThrough;
        saved.promptAcceptedFor = this.promptAcceptedFor;
        saved.keyCardShown = this.keyCardShown;
        saved.tourSeen = this.tourSeen;
        saved.sessionsUnused = this.sessionsUnused;
        saved.shareMods = this.shareMods ? null : Boolean.FALSE;
        saved.storeNoteRead = this.downloadsWarned;
        saved.antiCrashOfferOff = this.antiCrashOfferOff;
        saved.choicesMade = this.choicesMade;
        saved.favorites = this.favorites.stream().sorted().toList();
        saved.searchSetup = this.searchSetup.isEmpty() ? null : this.searchSetup;
        saved.searchPins = this.searchPins.isEmpty() ? null : this.searchPins;
        saved.storeHidden = this.storeHidden.isEmpty() ? null : this.storeHidden;
        saved.ignoredUpdates = this.ignoredUpdates.isEmpty() ? null : this.ignoredUpdates;
        saved.modsInColumns = this.modsInColumns ? Boolean.TRUE : null;
        saved.storeLocal = this.storeLocal ? Boolean.TRUE : null;
        this.toWrite.set(saved);
        this.writer.execute(this::write);
    }

    private void write() {
        synchronized (this.file) {
            SettingsJson saved = this.toWrite.getAndSet(null);
            if (saved == null) {
                return;
            }
            this.saveAnswers();
            try {
                this.file.save(saved);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] settings could not be saved; they hold until the game closes", e);
            }
        }
    }

    private static <E> E pick(List<E> order, int choice, E current) {
        return choice >= 0 && choice < order.size() ? order.get(choice) : current;
    }
}
