package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.concurrent.Steps;
import dev.moon.hotwire.engine.CrashGuard;
import dev.moon.hotwire.engine.ModShaderFiles;
import dev.moon.hotwire.engine.ModSoundFiles;
import dev.moon.hotwire.fabric.add.WorldReopen;
import dev.moon.hotwire.fabric.registration.ContentRemovals;
import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.registration.LiveConnections;
import dev.moon.hotwire.fabric.registration.ModelReloadCheck;
import dev.moon.hotwire.fabric.registration.ReloadedLists;
import dev.moon.hotwire.fabric.screen.HoldFrame;
import dev.moon.hotwire.fabric.version.LatePipelines;
import dev.moon.hotwire.fabric.version.ReloadBands;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.report.FreezeDump;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.FontTexture;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.GameRenderer;
//? if >=26.1 {
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.LightmapRenderStateExtractor;
//?} else if >=1.21.5 {
/*import net.minecraft.client.renderer.LightTexture;
*///?}
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
//? if >=1.21.4 {
import net.minecraft.client.renderer.special.SpecialModelRenderer;
//?}
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ResourceReload {
    private static final int FIRST_TEXTURE_UNIT = 0x84C0;
    private static final Logger LOGGER = LoggerFactory.getLogger(ResourceReload.class);
    private static final int LAYOUT_TRIES = 3;

    private static volatile boolean reloadedWhilePaused;

    private static volatile List<Throwable> failedTwice = List.of();

    private static volatile boolean leavingReload;
    private static volatile @Nullable String waitingReload;

    private static volatile boolean reloadedRenderers;

    private static volatile boolean wholeAfterHold;

    private static volatile long holdBegan = Long.MAX_VALUE;

    private static volatile Set<String> packsAtPause = Set.of();

    private static volatile List<String> comingOn = List.of();

    private static volatile boolean languageMade;
    private static volatile List<String> goingOff = List.of();
    private static volatile List<String> added = List.of();

    private static volatile List<String> awaitingAssets = List.of();
    static final Duration WAIT = Duration.ofMinutes(2);
    private static final Duration PAUSED_WAIT = Duration.ofSeconds(30);

    //? if >=1.21.9 {
    private static final List<Class<?>> RENDERERS = List.of(EntityRenderer.class, BlockEntityRenderer.class,
            EntityModel.class, SpecialModelRenderer.class);
    //?} else {
    /*private static final List<Class<?>> RENDERERS = List.of(EntityRenderer.class, BlockEntityRenderer.class,
            EntityModel.class);
    *///?}

    private static final List<Class<?>> SHORT_LIVED = List.of(Screen.class, Particle.class, SoundInstance.class);

    private static final List<Class<?>> LIGHTS = List.of(
            //? if >=26.1 {
            Lightmap.class
            //?} else if >=1.21.5 {
            /*LightTexture.class
            *///?}
    );
    private static final List<Class<?>> RESOURCES = List.of(FontSet.class, FontTexture.class, Spellings.TEXTURE_CLASS,
            ModelManager.class);
    private static final List<Class<?>> LANGUAGE = List.of(LanguageManager.class, ClientLanguage.class);

    //? if >=1.21.4 && <1.21.9 {
    /*private static final List<Class<?>> RELOADED = List.of(MultiPackResourceManager.class, WeighedSoundEvents.class,
            SpecialModelRenderer.class);
    *///?} else {
    private static final List<Class<?>> RELOADED = List.of(MultiPackResourceManager.class, WeighedSoundEvents.class);
    //?}

    private static final List<Class<?>> FONTS = List.of(FontSet.class, FontTexture.class);

    private ResourceReload() {
    }

    static @Nullable String describePaused(Collection<String> newlyBuilt, Collection<String> reloadFor) {
        List<Class<?>> types = findLoaded(newlyBuilt);
        if ((!reloadFor.isEmpty() && !isMadeAsReloadBegins(reloadFor)) || hasAny(types, RELOADED)) {
            return Lang.get("hotwire.progress.reloading_models");
        }
        return hasAny(types, RENDERERS) ? Lang.get("hotwire.progress.rebuilding_renderers") : null;
    }

    static void closeWorldRenderer(Collection<String> newlyBuilt) {
        if (WorldRendererReset.holdsAny(findLoaded(newlyBuilt))) {
            GameHold.onGameAndWait(WorldRendererReset::close);
        }
    }

    static void remakeLanguage(Collection<String> rebuilt) {
        if (!comingOn.isEmpty() && hasAny(findLoaded(rebuilt), LANGUAGE)) {
            GameHold.onGameAndWait(() -> {
                loadLanguage(Minecraft.getInstance());
                languageMade = true;
            });
        }
    }

    private static @Nullable ClientLevel findLevelOf(ParticleEngine engine) {
        for (FieldSlots.Slot field : Fields.getReferenceFields(ParticleEngine.class, false)) {
            try {
                if (field.get(engine) instanceof ClientLevel level) {
                    return level;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.debug("[Hotwire] a field of the particles was not read", e);
            }
        }
        return null;
    }

    private static void loadLanguage(Minecraft game) {
        game.getLanguageManager().onResourceManagerReload(game.getResourceManager());
    }

    private static void resetTextureUnit(String internalName) {
        try {
            Method activate = Class.forName(internalName.replace('/', '.'), false,
                    ResourceReload.class.getClassLoader()).getMethod("_activeTexture", int.class);
            if (Modifier.isStatic(activate.getModifiers())) {
                activate.invoke(null, FIRST_TEXTURE_UNIT);
            }
        } catch (ReflectiveOperationException | LinkageError e) {
            LOGGER.warn("[Hotwire] the texture unit in use stays as it is: {}", e.toString());
        }
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static void rebuildRenderers(Collection<String> newlyBuilt, Collection<String> rebuilt,
            Collection<String> reloadFor) {
        boolean reloadAsked = !reloadFor.isEmpty();
        boolean packsAlone = reloadAsked && isMadeAsReloadBegins(reloadFor);
        List<Class<?>> types = findLoaded(newlyBuilt);
        boolean renderers = hasAny(types, RENDERERS);
        boolean reload = reloadAsked || renderers || hasAny(types, RELOADED);
        boolean screens = hasAny(types, List.of(Screen.class));
        boolean particles = hasAny(types, List.of(Particle.class));
        boolean sounds = hasAny(types, List.of(SoundInstance.class));
        boolean language = !languageMade && hasAny(findLoaded(rebuilt), LANGUAGE);
        boolean world = WorldRendererReset.isClosed() || WorldRendererReset.holdsAny(types);

        String unitsOf = rebuilt.stream().filter(name -> name.endsWith("/GlStateManager")).findFirst()
                .orElse(null);
        boolean pipelines = LatePipelines.isBuilderIn(rebuilt);
        boolean lights = hasAny(types, LIGHTS);
        if (!renderers && !screens && !particles && !sounds && !language && !reload && !world && unitsOf == null
                && !pipelines && !lights) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        try {
            GameHold.onGameBeforeNextFrame(() -> Steps.runEach(() -> {
                if (unitsOf != null) {
                    resetTextureUnit(unitsOf);
                }
            }, () -> {
                if (pipelines) {
                    LatePipelines.follow();
                }
            }, () -> {
                if (lights) {
                    remakeLights();
                }
            }, () -> {
                GameParts.getOngoingReload().awaitBegun(game);
                if (world) {
                    WorldRendererReset.run();
                    HoldFrame.drawIfDue();
                }
            }, () -> {
                boolean renderersOnly = !reloadAsked && !hasAny(types, RELOADED);
                if (reload && !reloadedWhilePaused && !(renderersOnly && reloadedRenderers)) {
                    if (!reloadAsked && !comingOn.isEmpty()) {
                        reloadedRenderers = true;
                        reloadedWhilePaused |= !renderersOnly;
                        List<String> soundsFrom = findSwitched();
                        GameParts.getBackgroundReload().beginAfterHold(() -> {
                            Runnable start = () -> startUnprofiled(() -> game.reloadResourcePacks());
                            if (!renderersOnly || wholeAfterHold || !ReloadListeners.runWithoutHeavy(game, start)) {
                                startWhole(game, soundsFrom);
                            }
                        });
                    } else {
                        boolean madeWithout = reloadAsked && !packsAlone;
                        long changed = System.nanoTime();
                        reloadWhilePaused(game, renderersOnly, packsAlone, madeWithout, false);
                        if (madeWithout) {
                            LeftAtlases.uploadAgain(changed);
                        }
                    }
                }
            }, () -> {
                if (particles) {
                    game.particleEngine.setLevel(findLevelOf(game.particleEngine));
                }
            }, () -> {
                if (sounds) {
                    game.getSoundManager().stop();
                }
            }, () -> {
                if (language) {
                    loadLanguage(game);
                }
            }, () -> {
                if (screens) {
                    ModViews.reopenScreen();
                }
            }), game).get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            List<String> made = new ArrayList<>();
            if (renderers) {
                made.add("renderers");
            }
            if (pipelines) {
                made.add("render pipelines");
            }
            if (lights) {
                made.add("the light texture");
            }
            if (world) {
                made.add("the world's renderer");
            }
            if (screens) {
                made.add("screens");
            }
            if (particles) {
                made.add("particles");
            }
            if (sounds) {
                made.add("sounds");
            }
            if (language) {
                made.add("language tables");
            }
            if (reload) {
                made.add("resources");
            }
            LOGGER.info("[Hotwire] the switch changed how {} are built; they were made again before the next frame",
                    String.join(", ", made));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.warn("[Hotwire] part of what the switch makes again could not be; F3+T makes the renderers", e);
        }
    }

    private static void remakeLights() {
        //? if >=1.21.5 {
        GameRenderer renderer = Minecraft.getInstance().gameRenderer;
        try {
            for (FieldSlots.Slot field : Fields.getDeclared(GameRenderer.class)) {
                Object held = field.isStatic() ? null : field.get(renderer);
                //? if >=26.1 {
                if (held instanceof Lightmap old) {
                    field.set(renderer, new Lightmap());
                    old.close();
                } else if (held instanceof LightmapRenderStateExtractor light) {
                    light.tick();
                }
                //?} else {
                /*if (held instanceof LightTexture old) {
                    LightTexture made = new LightTexture(renderer, Minecraft.getInstance());
                    field.set(renderer, made);
                    old.close();
                    made.tick();
                }
                *///?}
            }
        } catch (IllegalAccessException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the light texture stays as it was made", e);
        }
        //?}
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static void reloadForRenderers(boolean whole) {
        Minecraft game = Minecraft.getInstance();
        if (!whole) {
            if (leavingReload) {
                waitingReload = "the off before left the renderers as they were";
                LOGGER.info("[Hotwire] the off's reload for the renderers is left to the switch that follows it");
                return;
            }

            reloadedRenderers = true;
            List<String> soundsFrom = findSwitched();
            GameParts.getBackgroundReload().beginAfterHold(() -> {
                Runnable start = () -> startUnprofiled(() -> game.reloadResourcePacks());
                if (wholeAfterHold || !ReloadListeners.runWithoutHeavy(game, start)) {
                    startWhole(game, soundsFrom);
                }
            });
            return;
        }
        GameHold.onGameAndWait(() -> {
            GameParts.getOngoingReload().awaitBegun(game);
            reloadWhilePaused(game, false, false, false, false);
        });
    }

    public static void reloadBeforeFrame(String why, boolean wordsAlone, List<String> adding,
            BooleanSupplier listens) {
        reloadBeforeFrame(why, wordsAlone, adding, listens, Long.MIN_VALUE, null);
    }

    public static void reloadBeforeFrame(String why, boolean wordsAlone, List<String> adding,
            BooleanSupplier listens, long since, @Nullable Collection<String> patched) {
        Minecraft game = Minecraft.getInstance();
        added = List.copyOf(adding);
        if (reloadedWhilePaused) {
            LOGGER.info("[Hotwire] {}: the reload that made the game's objects again brought them", why);
            noteBroughtBy(adding, "the reload of the hold");
            return;
        }
        if (GameParts.getOngoingReload().awaitBegun(game, since)) {
            LOGGER.info("[Hotwire] {}: a reload already under way brought them", why);
            noteBroughtBy(adding, "a reload already under way");
            return;
        }
        if (wordsAlone && WordsReload.reload(game)) {
            noteBroughtBy(adding, "the words alone");
            return;
        }
        LOGGER.info("[Hotwire] {}; the game reloads its resources before its next frame", why);
        noteBroughtBy(adding, "a reload of its own");

        boolean shaders = ModShaderFiles.isAnyIn(adding);
        boolean alone = !shaders || !listens.getAsBoolean();
        boolean compiled = (patched != null && ShaderPrograms.followAdded(game, patched))
                || (shaders && alone && ShaderPrograms.compileWithAdded(game));
        reloadWhilePaused(game, false, false, shaders && !(compiled && alone), compiled);
    }

    private static final int NOTED = 8;
    private static final Deque<String> BROUGHT_BY = new ArrayDeque<>();

    private static void noteBroughtBy(List<String> mods, String how) {
        synchronized (BROUGHT_BY) {
            BROUGHT_BY.addLast(String.join(",", mods) + ": " + how);
            while (BROUGHT_BY.size() > NOTED) {
                BROUGHT_BY.removeFirst();
            }
        }
    }

    public static List<String> listBroughtBy() {
        synchronized (BROUGHT_BY) {
            return List.copyOf(BROUGHT_BY);
        }
    }

    public static void leaveReloadToNext(boolean leaves) {
        leavingReload = leaves;
    }

    public static void runWaitingReload() {
        String why = waitingReload;
        if (why != null) {
            run(why);
        }
    }

    public static void forgetPausedReload() {
        FreezeDump.onSwitchEnded();
        ShaderPrograms.forget();
        reloadedWhilePaused = false;
        reloadedRenderers = false;
        wholeAfterHold = false;
        holdBegan = Long.MAX_VALUE;
        added = List.of();
        packsAtPause = Set.of();
        GameParts.getModelCheck().forgetPause();
    }

    static void onComingOn(List<String> mods) {
        comingOn = List.copyOf(mods);
        languageMade = false;
    }

    static void restoreTrimmed(Collection<String> mods) {
        if (!GameParts.getPacks().isTrimmedListed(mods)) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        LOGGER.info("[Hotwire] the packs of {} come back whole with a reload after the hold, the game drawing", mods);
        wholeAfterHold = true;
        List<String> soundsFrom = findSwitched();
        GameParts.getBackgroundReload().beginAfterHold(() -> startWhole(game, soundsFrom));
    }

    public static void awaitIdle() {
        Minecraft game = Minecraft.getInstance();
        if (!game.isSameThread() && !GameHold.isUnbudgeted()) {
            GameParts.getOngoingReload().awaitIdle(game);
        }
    }

    static void onGoingOff(List<String> mods) {
        goingOff = List.copyOf(mods);
    }

    private static List<String> findSwitched() {
        List<String> switched = new ArrayList<>(comingOn);
        switched.addAll(goingOff);
        switched.addAll(added);
        return switched;
    }

    private static void startWhole(Minecraft game, List<String> switched) {
        startWhole(game, switched, false);
    }

    @SuppressWarnings("FutureReturnValueIgnored")

    private static void startWhole(Minecraft game, List<String> switched, boolean compiled) {
        wholeAfterHold = false;
        waitingReload = null;
        List<PreparableReloadListener> left = new ArrayList<>();
        if (!ModSoundFiles.isAnyIn(switched)) {
            left.add(game.getSoundManager());
        }
        PreparableReloadListener shaders = compiled ? ReloadBands.findShaderListener(game) : null;
        if (shaders != null) {
            left.add(shaders);
        }
        Runnable start = () -> startUnprofiled(() -> game.reloadResourcePacks());
        if (left.isEmpty() || !ReloadListeners.runWithout(game, left, start)) {
            start.run();
        }
    }

    static void beginWhole() {
        GameParts.getBackgroundReload().beginAfterHold(() -> startWhole(Minecraft.getInstance(), List.of()));
    }

    static void startUnprofiled(Runnable start) {
        String manager = ReloadableResourceManager.class.getName();
        Level was = LogManager.getLogger(manager).getLevel();
        if (!was.isLessSpecificThan(Level.DEBUG)) {
            PackChoices.runReselecting(start);
            return;
        }
        Configurator.setLevel(manager, Level.INFO);
        try {
            PackChoices.runReselecting(start);
        } finally {
            Configurator.setLevel(manager, was);
        }
    }

    public static List<Throwable> takeFailedTwice() {
        List<Throwable> failed = failedTwice;
        failedTwice = List.of();
        return failed;
    }

    @SuppressWarnings("FutureReturnValueIgnored")

    private static void reloadWhilePaused(Minecraft game, boolean renderersOnly, boolean packsAlone,
            boolean madeWithout, boolean compiled) {
        long began = System.nanoTime();
        if (!renderersOnly && !packsAlone) {
            waitingReload = null;
        }
        Tripwire.release(comingOn);

        comingOn.forEach(LoaderModList::show);
        packsAtPause = getAvailablePacks();
        holdBegan = System.nanoTime();
        noteOwnersAtPause();

        GameParts.getOngoingReload().clearDoneOverlay();

        if (comingOn.isEmpty() && !madeWithout) {
            reloadedWhilePaused = true;

            if (awaitingAssets.isEmpty() && !compiled) {
                ShaderPrograms.compileAgain(game);
            }
            if (leavingReload) {
                waitingReload = "the off before left the game's resources as they were";
                LOGGER.info("[Hotwire] the off's resource reload is left to the switch that follows it");
                return;
            }
            List<String> soundsFrom = findSwitched();
            GameParts.getBackgroundReload().beginAfterHold(() -> startWhole(game, soundsFrom, compiled));
            return;
        }

        if (packsAlone && GameParts.getBackgroundReload().beginNow(() -> startWhole(game, findSwitched()))) {
            reloadedWhilePaused = true;
            LOGGER.info("[Hotwire] the reload began with the game held and ends with it drawing: only packs made"
                    + " without a mod's setup waited for it");
            return;
        }
        LOGGER.info("[Hotwire] a reload with the game held, for what the switch's mods make in it");
        OngoingReload.Run run = OngoingReload.begin(() -> {
            if (!renderersOnly || !ReloadListeners.runWithoutHeavy(game,
                    () -> startUnprofiled(() -> game.reloadResourcePacks()))) {
                startWhole(game, findSwitched(), compiled);
            }
        });
        if (run == null) {
            LOGGER.warn("[Hotwire] the game put the resource reload off behind its loading overlay; it runs with the"
                    + " game");
            return;
        }
        boolean isWhole = !run.partial;
        ReloadInstance reload = run.reload;
        awaitWhilePaused(game, reload);
        Throwable first = reload.isDone() ? ReloadFailures.findFailure(reload) : null;
        if (first != null) {
            reload = runAgainWhilePaused(game, reload);
            isWhole = true;
        }
        reloadedWhilePaused |= isWhole;
        reloadedRenderers |= !isWhole;
        if (reload == null) {
            return;
        }
        if (!reload.isDone()) {
            LOGGER.info("[Hotwire] the resource reload held the game for {} s; it ends with the game drawing",
                    PAUSED_WAIT.toSeconds());

            logWorkers();
            return;
        }
        Throwable failure = ReloadFailures.findFailure(reload);
        if (failure != null && WorldReopen.isClosed()) {
            LOGGER.info("[Hotwire] the reload under the hold failed twice with the world closed: {}",
                    failure.toString());
            return;
        }
        if (failure != null) {
            LOGGER.error("[Hotwire] the resource reload run again under the hold failed as well; the game answers it"
                    + " as it answers any", failure);
            failedTwice = first == null ? List.of(failure) : List.of(first, failure);
            return;
        }
        LOGGER.info("[Hotwire] the resources were reloaded with the game held in {} ms{}",
                (System.nanoTime() - began) / 1_000_000, isWhole ? "" : ", for the renderers alone");
        if (isWhole && wholeAfterHold) {
            GameParts.getBackgroundReload().dropDue();
            wholeAfterHold = false;
        }
    }

    private static void awaitWhilePaused(Minecraft game, ReloadInstance reload) {
        awaitWhilePaused(game, reload::isDone);
    }

    static void awaitWhilePaused(Minecraft game, BooleanSupplier done) {
        long deadline = System.nanoTime() + PAUSED_WAIT.toNanos();
        LiveConnections.readDuring(() -> game.managedBlock(() -> {
            Spellings.replayRenderQueue();
            HoldFrame.drawIfDue();
            HoldFrame.freeIfDue();
            return done.getAsBoolean() || System.nanoTime() > deadline;
        }));
    }

    private static @Nullable ReloadInstance runAgainWhilePaused(Minecraft game, ReloadInstance failed) {
        Set<String> off = LoaderModList.getHidden();
        LOGGER.warn("[Hotwire] the resource reload under the hold failed; it runs again in whole",
                ReloadFailures.findFailure(failed));
        ReloadedLists.takeOutUnmade(off);

        HoldFrame.freeAll();
        LoadingOverlay overlay = ModViews.findLoadingOverlay();
        ReloadInstance again = overlay == null ? null : GameParts.getReloadFailures().runAgain(game, overlay, off);
        if (again != null) {
            awaitWhilePaused(game, again);
        }
        return again;
    }

    private static void noteOwnersAtPause() {
        Set<String> hidden = LoaderModList.getHidden();
        if (hidden.isEmpty() || !comingOn.isEmpty() || !awaitingAssets.isEmpty()) {
            return;
        }
        try {
            GameParts.getModelCheck().noteAtPause(hidden, FontReload.findFontManager());
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] what {} have in the game's models and fonts could not be read before the reload",
                    hidden, e);
        }
    }

    static void reloadResources(Collection<String> newlyBuilt, Collection<String> mods, boolean off,
            Set<String> packed) {
        try {
            boolean whole = reloadResourcesNow(newlyBuilt, mods, off, packed);

            if (!whole && !hasPackOf(mods) && OffWords.mayHaveWords(mods)) {
                OffWords.loadAgain();
            }
        } finally {
            ModelReloadCheck.forgetAhead();
        }
    }

    private static boolean reloadResourcesNow(Collection<String> newlyBuilt, Collection<String> mods, boolean off,
            Set<String> packed) {
        ModelReloadCheck owners = GameParts.getModelCheck();
        Set<String> available = getAvailablePacks();
        if (off) {
            Set<String> atPause = packsAtPause;
            mods.stream().filter(id -> available.contains(id) || atPause.contains(id)).forEach(packed::add);

            owners.rememberAtPause(mods);
        }
        List<String> packsGone = off ? List.of()
                : mods.stream().filter(packed::remove).filter(id -> !available.contains(id)).toList();

        boolean modelsAtOn = !off && owners.bakeAtOn(mods);
        boolean fontsAtOn = !off && owners.hasFontsAtOn(mods);
        if (reloadedWhilePaused) {
            return false;
        }

        if (off && GameParts.getOngoingReload().hasWholeEndedSince(holdBegan)) {
            LOGGER.info("[Hotwire] a whole reload since the hold made the game's resources without {}", mods);
            return false;
        }

        boolean models = (off ? owners.hasModelsOf(mods) : modelsAtOn)
                || (!off && mods.stream().anyMatch(ContentRemovals::isBack));
        FontManager manager = FontReload.findFontManager();
        boolean fonts = manager != null && (off ? owners.hasFontsOf(manager, mods) : fontsAtOn);

        boolean ownPack = off && hasPackOf(mods);
        List<Class<?>> resources = findLoaded(newlyBuilt).stream()
                .filter(type -> RESOURCES.stream().anyMatch(root -> root.isAssignableFrom(type))).toList();
        String changed = "the switch changed how " + resources.stream().map(Class::getSimpleName).toList()
                + " are built";
        if (off && leavingReload && (!resources.isEmpty() || models || fonts)) {
            waitingReload = "the off before left the game's resources holding " + mods + "'s";
            LOGGER.info("[Hotwire] the off's resource reload is left to the switch that follows it");
            return false;
        }
        if (!resources.isEmpty() && !models && packsGone.isEmpty() && !ownPack
                && resources.stream().allMatch(type -> hasAny(List.of(type), FONTS))) {
            FontReload.reloadFonts(changed, List.of());
        } else if (!resources.isEmpty()) {
            run(changed);
            return true;
        } else if (models && off && ModelReloadCheck.findModelOwners(mods).isEmpty()) {
            LOGGER.info("[Hotwire] the game's baked models held {}'s, each drawing what it wraps now: they are made"
                    + " anew with the game drawing", mods);
            List<String> soundsFrom = findSwitched();
            GameParts.getBackgroundReload().beginAfterHold(() -> startWhole(Minecraft.getInstance(), soundsFrom));
            return true;
        } else if (models && !off && !GameHold.isHeldByStart()) {
            runDrawing(mods + " bake their models in again");
            return true;
        } else if (models) {
            run(off ? "the game's baked models held " + mods + "'s" : mods + " bake their models in again");
            return true;
        } else if (fonts && packsGone.isEmpty() && !ownPack) {
            FontReload.reloadFonts(off ? "the game's fonts held " + mods + "'s" : mods + " make their fonts again",
                    off ? mods : List.of());
        } else if (fonts) {
            run("the game's fonts held " + mods + "'s, read through their own pack", mods);
            return true;
        } else if (!packsGone.isEmpty()) {
            run(packsGone + "'s resource packs come back, which a reload while they were off left out");
            return true;
        }
        return false;
    }

    static boolean hasPackGone(Collection<String> mods, Set<String> packed) {
        Set<String> available = getAvailablePacks();
        Set<String> atPause = packsAtPause;
        List<String> gone = mods.stream().filter(id -> (packed.contains(id) || atPause.contains(id))
                && !available.contains(id)).toList();
        if (!gone.isEmpty()) {
            LOGGER.info("[Hotwire] the packs of {} left with a reload since their off: a reload brings them back",
                    gone);
        }
        return !gone.isEmpty();
    }

    private static boolean hasPackOf(Collection<String> mods) {
        return Minecraft.getInstance().getResourceManager().listPacks().anyMatch(pack -> {
            String mod = Owners.findModOf(pack.getClass());
            return mod != null && mods.contains(mod);
        });
    }

    public static void layOutChat() {
        for (int tries = 0; tries < LAYOUT_TRIES; tries++) {
            try {
                Spellings.getChat().rescaleChat();
                return;
            } catch (ConcurrentModificationException e) {
                LOGGER.info("[Hotwire] another thread wrote to the chat as it was laid out");
            }
        }
    }

    private static void reportFailed(String why, Set<String> chosen) {
        if (ModViews.findLoadingOverlay() != null) {
            LOGGER.warn("[Hotwire] the resource reload ({}) did not finish in {} s; F3+T makes another", why,
                    WAIT.toSeconds());
            logReloadThreads();
            return;
        }
        Set<String> now = getChosenPacks();
        Set<String> off = LoaderModList.getHidden();
        List<String> dropped = chosen.stream().filter(id -> !now.contains(id) && !off.contains(id)).sorted()
                .toList();

        Throwable cause = GameParts.getReloadFailures().findLastFailure();
        if (dropped.isEmpty()) {
            LOGGER.error("[Hotwire] the resource reload ({}) failed, and the game kept the packs the player chose", why,
                    cause);
        } else {
            LOGGER.error("[Hotwire] the resource reload ({}) failed, and the game dropped the packs the player chose:"
                    + " {}", why, dropped, cause);
        }
    }

    private static Set<String> getChosenPacks() {
        try {
            return Set.copyOf(Minecraft.getInstance().getResourcePackRepository().getSelectedIds());
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    private static Set<String> getAvailablePacks() {
        try {
            return Set.copyOf(Minecraft.getInstance().getResourcePackRepository().getAvailableIds());
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    static boolean isRebuiltWhilePaused(Class<?> type) {
        return hasAny(List.of(type), RENDERERS) || hasAny(List.of(type), SHORT_LIVED)
                || hasAny(List.of(type), RELOADED) || ClientLanguage.class.isAssignableFrom(type)
                || Model.class.isAssignableFrom(type);
    }

    private static boolean isMadeAsReloadBegins(Collection<String> names) {
        List<Class<?>> types = findLoaded(names);
        return types.size() == names.size() && types.stream().allMatch(PackResources.class::isAssignableFrom);
    }

    private static List<Class<?>> findLoaded(Collection<String> names) {
        ClassLoader game = ResourceReload.class.getClassLoader();
        List<Class<?>> types = new ArrayList<>();
        for (String name : names) {
            try {
                types.add(Class.forName(name.replace('/', '.'), false, game));
            } catch (ClassNotFoundException | LinkageError e) {
            }
        }
        return types;
    }

    private static boolean hasAny(List<Class<?>> types, List<Class<?>> roots) {
        return types.stream().anyMatch(type -> roots.stream().anyMatch(root -> root.isAssignableFrom(type)));
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public static void startAgain(Minecraft game) {
        startUnprofiled(() -> game.reloadResourcePacks());
    }

    public static void awaitAssets(List<String> mods) {
        awaitingAssets = List.copyOf(mods);
        CrashGuard.awaitAssets(awaitingAssets);
    }

    @SuppressWarnings("ReferenceEquality")
    public static void endAssetWait() {
        List<String> ending = awaitingAssets;
        forgetPausedReload();
        Minecraft.getInstance().execute(() -> GameParts.getBackgroundReload().runAfterReload(() -> {
            if (awaitingAssets == ending) {
                awaitingAssets = List.of();
            }
            CrashGuard.onWaitEnded(ending, awaitingAssets);
        }));
    }

    public static boolean isAwaitingAssets() {
        return !awaitingAssets.isEmpty();
    }

    public static void noteRecoverySkipped(Exception cause) {
        LOGGER.info("[Hotwire] {} asked for a resource before the reload that brings their assets: {}", awaitingAssets,
                cause.getMessage());
    }

    public static void run(String why) {
        run(why, List.of());
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static void run(String why, Collection<String> closing) {
        waitingReload = null;

        Minecraft game = Minecraft.getInstance();

        if (GameHold.isHeldByStart() && !game.isSameThread()) {
            LOGGER.info("[Hotwire] {}; the game reloads its resources once the failed start lets it go", why);

            GameParts.getBackgroundReload().beginAfterHold(
                    () -> Tripwire.expect(closing, () -> startUnprofiled(() -> game.reloadResourcePacks())));

            GameParts.getBackgroundReload().runAfterReload(ResourceReload::layOutChat);
            return;
        }
        if (GameParts.getOngoingReload().awaitIdle(game)) {
            LOGGER.info("[Hotwire] {}: a reload already under way brought them", why);
            return;
        }
        LOGGER.info("[Hotwire] {}; the game reloads its resources", why);
        GameParts.getReloadFailures().forgetFailure();
        Set<String> chosen = getChosenPacks();
        try {
            CompletableFuture<Void> begun = new CompletableFuture<>();
            CompletableFuture<Void> reload = CompletableFuture.completedFuture(game).thenComposeAsync(on -> {
                List<CompletableFuture<Void>> started = new ArrayList<>();
                try {
                    Tripwire.expect(closing, () -> started.add(on.reloadResourcePacks()));
                } catch (RuntimeException | LinkageError thrown) {
                    begun.completeExceptionally(thrown);
                    throw thrown;
                }
                begun.complete(null);
                return started.getFirst();
            }, game);
            begun.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);

            long deadline = System.nanoTime() + WAIT.toNanos();
            while (ModViews.findLoadingOverlay() != null && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }

            GameParts.getOngoingReload().awaitIdle(game);
            if (!reload.isDone()) {
                game.submit(() -> { }).get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
                GameParts.getOngoingReload().awaitIdle(game);
            }
            if (!reload.isDone()) {
                reportFailed(why, chosen);
                return;
            }
            Minecraft.getInstance().execute(ResourceReload::layOutChat);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.warn("[Hotwire] the resource reload ({}) threw as it began", why, e);
        } catch (TimeoutException e) {
            LOGGER.warn("[Hotwire] the resource reload ({}) did not begin in {} s", why, WAIT.toSeconds(), e);
            logReloadThreads();
        }
    }

    private static void runDrawing(String why) {
        waitingReload = null;
        Minecraft game = Minecraft.getInstance();
        if (GameParts.getOngoingReload().awaitIdle(game)) {
            LOGGER.info("[Hotwire] {}: a reload already under way brought them", why);
            return;
        }
        LOGGER.info("[Hotwire] {}, with the game drawing", why);
        GameParts.getReloadFailures().forgetFailure();
        Set<String> chosen = getChosenPacks();
        List<String> soundsFrom = findSwitched();
        long began = System.nanoTime();
        GameParts.getBackgroundReload().beginAfterHold(() -> startWhole(game, soundsFrom));
        GameParts.getOngoingReload().awaitIdle(game);
        if (!GameParts.getOngoingReload().hasWholeEndedSince(began)) {
            reportFailed(why, chosen);
            return;
        }
        game.execute(ResourceReload::layOutChat);
    }

    private static volatile boolean workersLogged;

    static void logWorkers() {
        if (workersLogged) {
            return;
        }
        workersLogged = true;
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (thread.getName().startsWith("Worker-") && !isIdleInPool(stack)) {
                LOGGER.info("[Hotwire] {} ({}) at {}", new Telemetry.Plain(thread.getName()),
                        new Telemetry.Plain(thread.getState().name()),
                        Arrays.stream(stack).limit(12).map(frame -> frame.getClassName() + "." + frame.getMethodName())
                                .collect(Collectors.joining(" < ")));
            }
        });
    }

    private static boolean isIdleInPool(StackTraceElement[] stack) {
        for (int i = 0; i < Math.min(stack.length, 6); i++) {
            if (stack[i].getMethodName().equals("awaitWork")) {
                return true;
            }
        }
        return stack.length == 0;
    }

    private static void logReloadThreads() {
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (thread.getName().equals("Render thread") || thread.getName().startsWith("Worker-")) {
                LOGGER.warn("[Hotwire] {} at {}", thread.getName(), Arrays.stream(stack).limit(12)
                        .map(String::valueOf).collect(Collectors.joining(" < ")));
            }
        });
    }
}
