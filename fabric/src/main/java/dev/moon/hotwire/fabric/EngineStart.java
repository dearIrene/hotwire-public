package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.AddSupport;
import dev.moon.hotwire.add.LoaderClassTweaker;
import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.add.StartFaults;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.dev.DevSession;
import dev.moon.hotwire.engine.CacheLimit;
import dev.moon.hotwire.engine.CrashGuard;
import dev.moon.hotwire.engine.DevSetups;
import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.engine.InstalledMods;
import dev.moon.hotwire.engine.InstanceFolder;
import dev.moon.hotwire.engine.JvmParts;
import dev.moon.hotwire.engine.LastingMods;
import dev.moon.hotwire.engine.LifecycleListeners;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.engine.ModTripwire;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.engine.OwnThrowNotice;
import dev.moon.hotwire.engine.RestartOnlyFile;
import dev.moon.hotwire.engine.SeenUses;
import dev.moon.hotwire.engine.SwitchRunner;
import dev.moon.hotwire.engine.UnappliedMixins;
import dev.moon.hotwire.fabric.add.AddGameSide;
import dev.moon.hotwire.fabric.add.OpenLibraryRegistries;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.rebuild.GameMixinCopy;
import dev.moon.hotwire.fabric.rebuild.LivePluginShapes;
import dev.moon.hotwire.fabric.rebuild.MixinConfigs;
import dev.moon.hotwire.fabric.rebuild.MixinInternals;
import dev.moon.hotwire.fabric.registration.ConnectionLambdas;
import dev.moon.hotwire.fabric.registration.EventInvokers;
import dev.moon.hotwire.fabric.registration.InternedKeys;
import dev.moon.hotwire.fabric.registration.LiveConnections;
import dev.moon.hotwire.fabric.registration.MixinPlugins;
import dev.moon.hotwire.registration.FieldReferences;

import dev.moon.hotwire.fabric.registration.NetworkHandlers;
import dev.moon.hotwire.fabric.registration.PixelState;

import dev.moon.hotwire.fabric.registration.RegistryEntries;
import dev.moon.hotwire.fabric.registration.RegistryHolders;
import dev.moon.hotwire.fabric.report.MachineDetails;
import dev.moon.hotwire.fabric.screen.ModIcons;
import dev.moon.hotwire.fabric.screen.RootScreen;
import dev.moon.hotwire.fabric.update.UpdateGameSide;
import dev.moon.hotwire.fabric.version.LateAtlases;
import dev.moon.hotwire.fabric.version.ReloadedListHolders;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jvm.JarChannels;
import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.jvm.JvmAccessException;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.rebuild.ForeignPatches;
import dev.moon.hotwire.rebuild.GeneratedClasses;
import dev.moon.hotwire.rebuild.KnotInternals;
import dev.moon.hotwire.rebuild.LocalRefs;
import dev.moon.hotwire.rebuild.TransformerChain;
import dev.moon.hotwire.redefine.BuiltCodecs;
import dev.moon.hotwire.redefine.CachedMixes;
import dev.moon.hotwire.redefine.ClassFacts;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.FieldFacts;
import dev.moon.hotwire.redefine.FieldHolders;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.FinalWrites;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.InitHookReplay;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.ReplacedStatics;
import dev.moon.hotwire.redefine.SetupHandlerStatics;
import dev.moon.hotwire.redefine.ShutOverrides;
import dev.moon.hotwire.redefine.SiteCache;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.registration.AsyncLogging;
import dev.moon.hotwire.registration.FieldReferences;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.GameLibraries;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.GeneratedWrappers;
import dev.moon.hotwire.registration.Lambdas;
import dev.moon.hotwire.registration.ModLocks;
import dev.moon.hotwire.registration.ModThreadFinder;
import dev.moon.hotwire.registration.OffModSaves;
import dev.moon.hotwire.registration.OneConfigSaves;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.PipelineTables;
import dev.moon.hotwire.registration.QuietThreads;
import dev.moon.hotwire.registration.StaticCopies;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.HotwireLog;
import dev.moon.hotwire.report.LoggedFaults;
import dev.moon.hotwire.report.StartTimes;
import dev.moon.hotwire.store.PrismIndex;
import dev.moon.hotwire.switching.BestTimes;
import dev.moon.hotwire.switching.ModMixins;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.OffChecker;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.switching.SwitchApplier;
import dev.moon.hotwire.switching.SwitchHistory;
import dev.moon.hotwire.switching.SwitchTimes;
import dev.moon.hotwire.telemetry.ProblemSender;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.telemetry.UnclosedGame;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.Root;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import dev.moon.hotwire.ui.panels.BrokenModRun;
import dev.moon.hotwire.ui.widgets.IconPixels;
import dev.moon.hotwire.update.LiveNames;
import dev.moon.hotwire.update.OldStatics;
import dev.moon.hotwire.update.SwapAtClose;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateQueue;
import dev.moon.hotwire.update.UpdateSupport;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class EngineStart {
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineStart.class);
    private static final Set<JvmAccessException.Reason> OF_THE_JAVA = Set.of(
            JvmAccessException.Reason.NO_INSTRUMENT_MODULE, JvmAccessException.Reason.AGENT_DID_NOT_START,
            JvmAccessException.Reason.NO_REDEFINITION);

    static final int SESSIONS_UNUSED = 3;

    private EngineStart() {
    }

    static JvmParts bind(InstalledMods installed, Progress progress, GameReports reports, UpdateFolders folders,
            UpdateQueue queue, Path gameDir, ModIcons icons, @Nullable Instrumentation reached)
            throws JvmAccessException {
        StartTimes.Laps laps = StartTimes.startLaps("engine bind: ");
        Instrumentation instrumentation = reached != null ? reached : JvmAccess.getInstrumentation(
                findHotwireJarIfKnown(), gameDir.resolve("hotwire").resolve("agent"));
        JarChannels.open(instrumentation);
        LOGGER.info("[Hotwire] {} open jars read on through an interrupt", JarChannels.makeUninterruptible());
        laps.endLap("reach the JVM, open jars");
        KnotInternals knot = KnotInternals.bind();
        Telemetry.setLoadedClasses(knot::findLoadedNamed);
        SetupHandlerStatics.findClassesWith(knot::findLoadedClass);
        PipelineTables.setPipeline(ReloadedListHolders::findPipelineType);
        MixinInternals mixin = MixinInternals.bind();
        LocalRefs.prepare();
        laps.endLap("reach Knot and Mixin");
        Set<String> loadedIds = new HashSet<>();
        FabricLoader.getInstance().getAllMods().forEach(mod -> loadedIds.add(mod.getMetadata().getId()));
        Map<String, ModMixins> mixins = MixinConfigs.withCodeAdded(
                ModMixins.readAll(installed.getGraphJars(), loadedIds), mixin.getConfigObjects());

        SiteCache.finish();
        laps.endLap("wait for the call sites' notes");
        if (HandlerGuards.ENABLED) {
            Set<String> fixed = new HashSet<>();
            mixins.keySet().stream().filter(id -> !ModPolicy.isSwitchable(id)).forEach(fixed::add);
            fixed.add("hotwire");
            Set<String> fixedMixins = new HashSet<>();
            mixins.forEach((id, mod) -> {
                if (fixed.contains(id)) {
                    fixedMixins.addAll(mod.owns());
                }
            });
            HandlerGuards.leaveHandlersOf(fixed, fixedMixins);
            mixins.forEach((id, mod) -> {
                if (ModPolicy.isSwitchable(id)) {
                    TripwireSites.registerClasses(id, mod.owns(), (name, length) -> GameLibraries.has(name, length, null));
                }
            });
            TripwireSites.packClasses();
        }
        laps.endLap("read the mixin configs, call sites");
        GameClasses classes = new GameClasses(knot, HotwireEngine.class.getClassLoader(), mixin::findMadeClass,
                mixin::withAimedAlso);

        HandlerGuards.readOriginalsWith(classes::readOriginalBytes);
        SwitchApplier applier = new SwitchApplier(
                new ClassRebuilder(instrumentation, GameMixinCopy.create(mixin, MixinConfigs.readDecorations(
                        mixins, mixin), classes::findOriginalBytes), mixin::getArgsClassFor),
                classes, mixins, mixins.keySet(), MixinConfigs.findUnowned(mixin.getConfigs(), mixins),
                mixin.getConfigs());
        HandlerGuards.readOverwritersWith(applier.getCarriedMixins()::findOverwriters);
        LoadedClassBytes running = applier.getRebuilder().getLoadedBytes();
        Telemetry.setRunningClasses(type -> {
            byte[] known = running.findKnown(type);
            return known != null ? known : running.findDefinedInGame(type);
        }, applier.getRebuilder()::isAsLaunched);
        GameParts.getLifecycle().readGameWith(() -> {
            byte[] mixed = applier.getRebuilder().findMixedNow(Type.getInternalName(Minecraft.class));
            return mixed != null ? mixed : running.findDefinedInGame(Minecraft.class);
        });
        laps.endLap("applier and Mixin copy");
        long limit = (long) CacheLimit.read(CacheLimit.findCacheFolder()) << 20;
        LivePluginShapes shapes = new LivePluginShapes();
        CachedMixes mixes = applier.getRebuilder().getCache();
        mixes.cacheIn(CacheStore.open(CacheLimit.findCacheFolder().resolve("mixed"), "mixed", limit), LivePluginShapes::ask);
        CacheLimit.fitLater(CacheLimit.findCacheFolder(), limit, cap -> {
            mixes.setLimitBytes(cap);
            mixes.trim();
        });
        FileHashes.storeIn(CacheLimit.findCacheFolder().resolve("jar-hashes.txt"));
        laps.endLap("open the switch cache");
        applier.getRebuilder().getHooks()
                .sendGeneratedTo(new GeneratedClasses(gameDir.resolve("hotwire").resolve("generated")) ::write);
        laps.endLap("clear the generated classes");
        ClassFileTransformer loadTimeMixer = applier.makeLoadTimeMixer();
        TransformerChain.setMixedAsItLoads(name -> applier.isMixedAsItLoads(name.replace('.', '/')));
        TransformerChain.dropOfOffWith(thrown -> {
            try {
                String mod = MixinInternals.findUnappliedOwner(thrown);
                boolean dropped = mod != null && applier.isOffSinceLaunch(mod)
                        && MixinInternals.dropUnapplied(thrown);
                if (dropped) {
                    LOGGER.info("[Hotwire] a mixin of {}, which is off, could not apply to a class that loads; the"
                            + " class loads without it", mod);
                }
                return dropped;
            } catch (RuntimeException | LinkageError e) {
                LOGGER.debug("[Hotwire] whose mixin could not apply was not told: {}", e.toString());
                return false;
            }
        });
        InitHookReplay.nameSucceededWith(LiveNames::findOwnKeys);
        GameParts.getCommands().readUsesFrom(installed::getGraph);
        GameParts.getPacks().readContainersWith(id -> installed.getGraph().getContainers(id));
        Linker.setMixinOwners(applier.getCarriedMixins()::findModShipping);
        Lambdas.readPatchedWith(applier.getCarriedMixins()::isPatched);
        StartFaults.readChangedWith(type -> applier.getCarriedMixins().isPatched(type)
                && !applier.getRebuilder().isAsLaunched(type));

        StartFaults.readWidenedWith(LoaderClassTweaker::isNamed);
        laps.endLap("load-time mixer, hooks");
        TransformerChain chain = TransformerChain.bind(ForeignPatches.makeOwnerFinder(installed.getGraphJars()));
        ForeignPatches foreign = findForeignPatches(instrumentation, installed, applier, chain);

        applier.rebuildAlsoWith((switched, on) -> {
            Set<String> also = new HashSet<>(foreign == null ? Set.of() : foreign.findClassesFor(switched, on));
            also.addAll(ShutOverrides.findOwnersFor(switched));
            return also;
        });
        if (foreign != null) {
            applier.rebuildLateWith(foreign::findLoadedMeanwhile);
        }

        laps.endLap("foreign patches");
        OffChecker offChecker = new OffChecker(GameRegistrations.getJournal(), () -> {
            ModThreadFinder threads = ModThreadFinder.ofLiveThreads(Owners::findModOrShipper,
                    classes::findLoadedNamed, Tripwire::isLinking);
            SwitchTimes.mark("off check: threads");
            return id -> {
                List<String> still = new ArrayList<>(threads.findRunning(id).stream()
                        .filter(thread -> !thread.isOwn()).map(ModThreadFinder.ModThread::describe).toList());

                still.addAll(RegistryEntries.describe(id));
                return still;
            };
        });
        ModPolicy.setSeenUses(new SeenUses(FabricLoader.getInstance().getConfigDir().resolve("hotwire/uses.json"),
                id -> installed.find(id).map(ModManifest::version).orElse(null)));
        ModPolicy.setStaying(applier::patchesLiveBackend);
        ModPolicy.setGone(installed::isDeleted);
        laps.endLap("off checker, seen uses");
        ModTripwire tripwire = new ModTripwire(instrumentation, applier.getRebuilder(), classes::findLoaded);
        applier.addRider(tripwire.getRide());
        laps.endLap("tripwire");
        FieldReferences fieldReferences = new FieldReferences(instrumentation, applier.getRebuilder(),
                classes::findOriginalBytes, classes::readOriginalBytes, classes::readPoolBytes,
                mod -> installed.getGraphJars().stream().filter(jar -> jar.manifest().id().equals(mod)).findFirst()
                        .map(jar -> jar.patches().patches()).orElse(Set.of()), mod -> findHandedTo(mod, installed),
                mixin::getGeneratedBy);
        OpenLibraryRegistries.setInitialized(fieldReferences::isInitialized);
        InitHookReplay.writeStaticsWith(fieldReferences::writeStatic);
        ReplacedStatics.swapWith(replaced -> {
            LiveConnections.swap(replaced);
            StaticCopies.swap(replaced);
        });
        ReplacedStatics.findKeptWith(fieldReferences::findKept);
        BuiltCodecs.readWith(fieldReferences);
        ReplacedStatics.readAheadWith(fieldReferences::readAhead);
        ReplacedStatics.followWith(LateAtlases::follow);
        FinalWrites.writeWith(fieldReferences::writeFinal);
        FieldSlots.readStaticsWhen(fieldReferences::isInitialized);

        FieldHolders.catchUpOn(thread -> isGameOrServerThread(), Minecraft.getInstance());
        laps.endLap("field references, statics");
        RestartOnlyFile restartOnly = new RestartOnlyFile(FabricLoader.getInstance().getConfigDir()
                .resolve("hotwire/restart-only.json"), id -> installed.find(id).map(ModManifest::version).orElse(null));
        ModSwitcher switcher = new ModSwitcher(installed.getGraph(), ModPolicy.makePlannerFor(installed.getGraph()),
                applier, progress, GameRegistrations.getJournal(),
                GameParts.getLifecycle().makeLifecycle(GameRegistrations.getJournal(), Minecraft.getInstance()),
                new ModSwitcher.Checks(mod -> fieldReferences.hasRemovedFrom(mod)
                        || NetworkHandlers.hasLostConnection(mod), new ConnectionLambdas(instrumentation,
                                applier::findClassesPatchedBy, classes::findLoaded)::findAmong,
                        new RegistryHolders(instrumentation)::findOwnedBy, restartOnly.findCurrent(),
                        restartOnly::add));
        LifecycleListeners.setIsOn(switcher::isOn);

        LifecycleListeners.add(new OneConfigSaves(LifecycleListeners::isListening));
        laps.endLap("switcher");
        Tripwire.setOwnLocks(new ModLocks(instrumentation, fieldReferences::isInitialized)::of);
        applier.putRightAfterRebuildWith((rebuilt, rehashed) -> {
            InternedKeys.refresh(rebuilt);
            fieldReferences.rehash(rehashed);
            EventInvokers.rebuild(rebuilt, classes::findLoaded, fieldReferences::isInitialized);
        });
        laps.endLap("reopen checks, locks, health");
        SwitchRunner runner = new SwitchRunner(switcher, offChecker, reports, tripwire, fieldReferences,
                new AsyncLogging(applier.getRebuilder(), instrumentation),
                new GeneratedWrappers(applier.getRebuilder(),
                mixin::getGeneratedBy), new GameSwitchUnits(new MixinPlugins(mixin::getConfigObjects,
                        mixin.getProcessor()), shapes), installed, chain);
        AddSupport adds = new AddSupport(installed, applier, switcher, classes, reports, gameDir, folders, queue,
                icons, new AddGameSide(), ids -> runner.turnOff(ids).result(),
                ids -> runner.takeBackFailedStart(ids).result(), runner::readAheadForAll);
        UpdateSupport updates = new UpdateSupport(installed, applier, switcher, classes, folders, queue, reports,
                icons, adds.getAdder(), ids -> SwitchRunner.runQuietly(() -> runner.turnOff(ids)).result(),
                ids -> SwitchRunner.runQuietly(() -> runner.turnOn(ids)).result(),
                leaving -> OldStatics.takeOut(leaving, LoadedClassList.of(instrumentation),
                        fieldReferences::isInitialized, classes::findOriginalBytes), new UpdateGameSide());
        adds.getAdder().setCarriedLibraries(updates);
        runner.setWaitingEntrypoints(updates::runWaitingEntrypoints);
        laps.endLap("runner, adds, updates");
        return new JvmParts(runner, adds, updates, instrumentation, loadTimeMixer, classes);
    }

    private static @Nullable ForeignPatches findForeignPatches(
            Instrumentation instrumentation, InstalledMods installed, SwitchApplier applier,
            @Nullable TransformerChain chain) {
        if (chain == null) {
            return null;
        }
        applier.getRebuilder().getHooks().setAfterMixin(chain::apply);
        ConstantPools pools = ConstantPools.open(instrumentation);
        if (pools == null) {
            return null;
        }
        return new ForeignPatches(instrumentation, chain, pools, HotwireEngine.class.getClassLoader(),
                installed.getGraphJars());
    }

    private static void describeTrace(Throwable thrown, StringBuilder out, String prefix) {
        out.append(prefix).append(thrown).append('\n');
        for (StackTraceElement frame : thrown.getStackTrace()) {
            out.append("\tat ").append(frame).append('\n');
        }
        for (Throwable suppressed : thrown.getSuppressed()) {
            describeTrace(suppressed, out, "Suppressed: ");
        }
        Throwable cause = thrown.getCause();
        if (cause != null) {
            describeTrace(cause, out, "Caused by: ");
        }
    }

    private static void forgetStartFailure(Path gameDir) {
        try {
            Files.deleteIfExists(gameDir.resolve("hotwire").resolve("logs").resolve(HotwireLog.START_FAILURE));
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] the last start's failure could not be deleted: {}", e.toString());
        }
    }

    static void writeStartFailure(Path gameDir, Throwable failure) {
        StringBuilder trace = new StringBuilder();
        describeTrace(failure, trace, "");
        try {
            Path logs = gameDir.resolve("hotwire").resolve("logs");
            Files.createDirectories(logs);
            Files.writeString(logs.resolve(HotwireLog.START_FAILURE), trace.toString());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the start's failure could not be written down", e);
        }
    }

    private static String tellWhyNot(Throwable failure) {
        String line = Lang.get("hotwire.switch.no_instrument");
        boolean ofJava = lacksInstrumentLibrary(failure) || (failure instanceof JvmAccessException refused
                && OF_THE_JAVA.contains(refused.getReason()));
        return ofJava ? line + " " + Lang.get("hotwire.switch.other_java", Runtime.version()) : line;
    }

    static boolean lacksInstrumentLibrary(Throwable failure) {
        for (Throwable at = failure; at != null; at = at.getCause()) {
            if (at instanceof UnsatisfiedLinkError || (at instanceof NoClassDefFoundError
                    && String.valueOf(at.getMessage()).contains("sun.instrument.InstrumentationImpl"))) {
                return true;
            }
        }
        return false;
    }

    static @Nullable Path findSwapperJar(UpdateFolders folders) {
        Path known = findHotwireJarIfKnown();
        if (known != null && Files.isRegularFile(known)) {
            return known;
        }
        try (Stream<Path> jars = Files.list(folders.mods())) {
            return jars.filter(jar -> jar.getFileName().toString().startsWith("hotwire-")
                    && jar.getFileName().toString().endsWith(".jar") && SwapAtClose.canRunFrom(jar)).findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static @Nullable Path findHotwireJarIfKnown() {
        try {
            Path jar = findHotwireJar();
            return jar.getFileSystem().equals(FileSystems.getDefault()) ? jar : null;
        } catch (JvmAccessException | RuntimeException e) {
            return null;
        }
    }

    static Path findHotwireJar() throws JvmAccessException {
        Optional<Path> origin = FabricLoader.getInstance().getModContainer(HotwireClient.ID)
                .flatMap(mod -> mod.getOrigin().getPaths().stream().findFirst());
        if (origin.isEmpty()) {
            throw new JvmAccessException(JvmAccessException.Reason.NOT_AN_AGENT_JAR, "Hotwire's own jar is not known",
                    null);
        }
        return origin.get();
    }

    private static Set<String> findHandedTo(String mod, InstalledMods installed) {
        Set<String> named = new HashSet<>();
        FabricLoader loader = FabricLoader.getInstance();
        loader.getModContainer(mod).ifPresent(container -> {
            container.getMetadata().getCustomValues().keySet().forEach(key -> named.add(getNamespace(key)));
            if (container.getMetadata() instanceof LoaderModMetadata metadata) {
                metadata.getEntrypointKeys().forEach(key -> named.add(getNamespace(key)));
            }
        });
        named.removeIf(id -> id.equals(mod) || !installed.isInstalled(id));
        return named;
    }

    private static String getNamespace(String key) {
        int colon = key.indexOf(':');
        return colon < 0 ? key : key.substring(0, colon);
    }

    private static String findVersion(FabricLoader loader, String id) {
        return loader.getModContainer(id).map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }

    static Consumer<String> installTelemetry(FabricLoader loader, Path gameDir, HotwireSettings settings,
            boolean hearLog) {
        if (hearLog) {
            LoggedFaults.install();
        }

        ProblemSender problems = new ProblemSender(settings::isSendProblemsOn, settings::isSendProblemsAsked,
                settings::answerSendProblems, loader.isModLoaded("hotwire-harness"));
        Path dry = System.getProperty("hotwire.telemetry.dry") == null ? null
                : gameDir.resolve("hotwire/telemetry-dry.jsonl");
        if (dry != null) {
            problems.askInTests();
        }
        Consumer<String> told = event -> {
                    problems.accept(event);
                    if (dry != null) {
                        try {
                            Files.writeString(dry, event + System.lineSeparator(), StandardOpenOption.CREATE,
                                    StandardOpenOption.APPEND);
                        } catch (IOException e) {
                        }
                    }
                };
        Telemetry.install(Map.of("hotwire", findVersion(loader, "hotwire"), "minecraft",
                findVersion(loader, "minecraft"), "loader", "fabric", "fabricloader",
                findVersion(loader, "fabricloader"), "java", Runtime.version().toString(), "os",
                System.getProperty("os.name", ""), "heap_mb",
                Long.toString(Runtime.getRuntime().maxMemory() >> 20),

                "cpus", Integer.toString(Runtime.getRuntime().availableProcessors()),

                "session", UUID.randomUUID().toString()),

                id -> id == null ? null : loader.getModContainer(id)
                        .map(mod -> mod.getMetadata().getVersion().getFriendlyString())
                        .orElseGet(() -> LoaderModList.findHiddenVersion(id)),
                () -> loader.getAllMods().stream().map(mod -> mod.getMetadata().getId() + "@"
                        + mod.getMetadata().getVersion().getFriendlyString()).sorted().toList(),
                told);
        return told;
    }

    static HotwireEngine start(Early early) throws IOException {
        FabricLoader loader = FabricLoader.getInstance();
        Path gameDir = loader.getGameDir();
        StartTimes.Laps laps = StartTimes.startLaps("engine start: ");
        HotwireSettings settings = early.settings();
        settings.writeWith(write -> Thread.ofPlatform().daemon().name("hotwire-settings-save").start(write));
        InstalledMods installed = early.mods().take(loader, settings);
        laps.endLap("read the installed mods");
        Progress progress = new Progress();
        Telemetry.setAddReloads(ResourceReload::listBroughtBy);
        Consumer<String> told = installTelemetry(loader, gameDir, settings, true);
        UnclosedGame.start(gameDir.resolve("hotwire/unclosed.json"), told);
        GameReports reports = new GameReports(installed::nameOf, new MachineDetails());
        UpdateFolders folders = InstanceFolder.findUpdateFolders(ModsFolder.find(loader));
        UpdateQueue queue = new UpdateQueue(folders.queueFile());
        LastingMods.open(ModsFolder.find(loader));
        if (LastingMods.isOutOfReach(ModsFolder.find(loader))) {
            LOGGER.info("[Hotwire] the launcher resets the mods folder as the game closes, where the game cannot"
                    + " reach: changes to mods last for this session");
            settings.setOffsCannotLast();
            AtomicBoolean said = new AtomicBoolean();
            ActionJournal.setAfterChange(() -> {
                if (said.compareAndSet(false, true)) {
                    Notices.show("Hotwire", Lang.get("hotwire.notice.folder_resets"));
                }
            });
        } else {
            ActionJournal.setAfterChange(LastingMods::syncSoon);
        }
        SwitchHistory.open(loader.getConfigDir().resolve("hotwire/history.json"));
        BestTimes.open(loader.getConfigDir().resolve("hotwire/records.txt"));
        BestTimes.listen(beaten -> {
            List<String> asked = beaten.asked().isEmpty() ? beaten.ids() : beaten.asked();
            String who = installed.nameOf(asked.getFirst());
            int others = beaten.ids().size() - 1;
            Notices.show(Notice.ofRecord(Lang.get("hotwire.record.title"), (others == 0 ? who
                    : Lang.get("hotwire.record.with", who, others)) + ": " + Lang.get(beaten.off()
                    ? "hotwire.record.off" : "hotwire.record.on", BestTimes.format(beaten.millis())) + " "
                    + Lang.get("hotwire.record.was", BestTimes.format(beaten.before()))));
        });
        RootScreen.pauseWith(settings::isPausing);
        ModPolicy.setNestedJars(settings.getNestedJars());

        ModIcons icons = new ModIcons(installed,
                () -> settings.isSmallRows() ? IconPixels.SMALL_LIST_BOX : IconPixels.LIST_BOX);
        AheadWork.runWhenAsked("icons", () -> icons.readAhead(installed.getTopLevel()));
        laps.endLap("settings, folders, icons");
        HotwireEngine engine;
        try {
            JvmParts parts = bind(installed, progress, reports, folders, queue, gameDir, icons,
                    early.instrumentation());
            laps.endLap("bind, in all");
            engine = new HotwireEngine(installed, progress, reports, folders, queue, settings, icons,
                    new HotwireEngine.Bound.Ready(parts), new EngineGameSide(early));
            parts.updates().getUpdater().setLiveUpdates(settings::isLiveUpdateOn);
            laps.endLap("make the engine");
            HotwireEngine made = engine;
            FieldReferences.useMods(made::findSwitchable);
            SoundRestart.findChangedWith(parts.runner().getSwitcher()::findChangedBy);
            InitHookRuns.runAsAtStartWith(PixelState::runAsAtStart);
            new SwapAtClose(queue, folders, findHotwireJar()).arm();
            QuietThreads.install();
            laps.endLap("swap at close, quiet threads");
            LoadedClassBytes loadedBytes = parts.adds().getApplier().getRebuilder().getLoadedBytes();
            GameClasses classes = (GameClasses) parts.classes();
            Function<Class<?>, byte @Nullable []> running = type -> {
                if (type.isHidden()) {
                    return null;
                }
                byte[] known = loadedBytes.findKnown(type);
                if (known == null) {
                    known = loadedBytes.findAsLoaded(Type.getInternalName(type));
                }

                return known != null ? known : loadedBytes.findDefinedInGame(type);
            };
            Fields.readWith(classes::isLoadedNamed, type -> {
                byte[] known = running.apply(type);
                if (known != null || type.isHidden()) {
                    return known;
                }

                return isOfJdkOrLauncher(type) ? readOwnFile(type)
                        : classes.readOriginalBytes(Type.getInternalName(type));
            }, new FieldFacts(new ClassFacts(loadedBytes, Owners::findCodeJar, classes::isReadAsFiled,
                    () -> CacheStore.open(CacheLimit.findCacheFolder().resolve("statics"), "statics", ClassFacts.CAP)),
                    running), classes::findLoadedNamed);
            laps.endLap("fields");

            parts.runner().getSwitcher().getFiller().watchInUse(Root::isInUse);
            AheadWork.runWhenAsked("switch cache", () -> {
                if (settings.isAutoFillOn()) {
                    parts.runner().getSwitcher().getFiller().fillAll(false);
                } else {
                    parts.runner().getSwitcher().getFiller().fillChanged();
                }
            });

            AheadWork.runWhenAsked("used", settings::markUsed);
            if (Flags.AHEAD_AT_START || DevSetups.get().inSetup()) {
                AheadWork.ask();
            } else {
                settings.countSession(SESSIONS_UNUSED);
            }
            laps.endLap("switch cache");
            forgetStartFailure(gameDir);
        } catch (JvmAccessException | RuntimeException | LinkageError e) {
            if (lacksInstrumentLibrary(e) || (Runtime.version().pre().isPresent()
                    && e instanceof JvmAccessException refused && refused.getReason() == JvmAccessException.Reason.AGENT_DID_NOT_START)) {
                LOGGER.info("[Hotwire] Switching mods is not possible on this Java ({}): {}", Runtime.version(),
                        e.getMessage());
            } else {
                LOGGER.error("[Hotwire] Switching mods is not possible in this game: {}", e.getMessage(), e);
            }
            writeStartFailure(gameDir, e);
            engine = new HotwireEngine(installed, progress, reports, folders, queue, settings, icons,
                    new HotwireEngine.Bound.Refused(tellWhyNot(e)),
                    new EngineGameSide(early));

            Path hotwire = findSwapperJar(folders);
            if (hotwire != null) {
                new SwapAtClose(queue, folders, hotwire).arm();
            }
        }
        engine.cleanUpdateFolders();
        laps.endLap("clean the update folders");
        HotwireEngine started = engine;
        OffCodeNotice.install(started, installed);
        OffModSaves.install(installed::nameOf);
        BiConsumer<String, Boolean> say = (line, bad) -> {
            started.showMessage(line, bad);
            started.refreshScreen();
        };
        CrashGuard.install(installed, engine.getTasks(), () -> {
            JvmParts parts = started.findParts();
            return parts == null ? null : parts.runner();
        }, say, started::writeReport, () -> started.getSettings().isAntiCrashOn(),
                () -> !started.getSettings().isAntiCrashOn() && !started.getSettings().isAntiCrashOfferOff(),
                id -> DevSession.isDevMod(id) && started.getSettings().isDevCatchOn(DevSetups.get().inSetup()),
                new UnappliedMixins() {
                    @Override
                    public @Nullable String findOwner(Throwable thrown) {
                        return MixinInternals.findUnappliedOwner(thrown);
                    }

                    @Override
                    public boolean dropFrom(Throwable thrown) {
                        return MixinInternals.dropUnapplied(thrown);
                    }
                }, (site, thrown) -> CrashReports.makeForCaught(started.getTasks(), site, thrown));
        OwnThrowNotice.install(engine.getTasks(), say,
                why -> started.writeReport(Lang.get("hotwire.report.file.hotwire_error"), why));
        JvmParts ready = started.findParts();
        if (ready != null) {
            ready.runner().setAfterOff(result -> {
                if (!BrokenModRun.isUnderWay()) {
                    started.getDisabled().disableAfter(result);
                }

                started.checkQueueAfterOff();
            });
            ready.runner().setBeforeOn(started.getDisabled()::restore, started.getDisabled()::undoRestore);
            ready.adds().turnOnWith(ids -> ready.runner().turnOn(ids).result());
        }
        CrashReports.watch(engine.getTasks(), engine.getZips());
        engine.getTasks().run("Prism's notes", PrismIndex::putBackUnused);
        laps.endLap("crash guards and notices");
        HotwireEngine made = engine;
        ProblemSender problems = ProblemSender.get();
        if (problems != null) {
            problems.setOutdated(() -> !made.findNewerHotwire().isEmpty());
        }
        return engine;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isOfJdkOrLauncher(Class<?> type) {
        ClassLoader defining = type.getClassLoader();
        return defining == null || defining == ClassLoader.getPlatformClassLoader()
                || defining == ClassLoader.getSystemClassLoader();
    }

    private static byte @Nullable [] readOwnFile(Class<?> type) {
        try (InputStream in = type.getResourceAsStream("/" + Type.getInternalName(type) + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isGameOrServerThread() {
        Minecraft game = Minecraft.getInstance();
        MinecraftServer server = GameClasses.findServer(game);
        return game.isSameThread() || (server != null && server.isSameThread());
    }
}
