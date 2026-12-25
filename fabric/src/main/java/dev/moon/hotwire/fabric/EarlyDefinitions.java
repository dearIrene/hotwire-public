package dev.moon.hotwire.fabric;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.dev.DevSession;
import dev.moon.hotwire.engine.CacheLimit;
import dev.moon.hotwire.engine.DevSetups;
import dev.moon.hotwire.engine.EarlyFlags;
import dev.moon.hotwire.engine.EarlyModsReader;
import dev.moon.hotwire.engine.GameClassIndex;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.jar.ModRoots;
import dev.moon.hotwire.jar.ZipBytes;
import dev.moon.hotwire.jvm.JvmAccessException;
import dev.moon.hotwire.jvm.ReleasePart;
import dev.moon.hotwire.jvm.WalkCompiles;
import dev.moon.hotwire.rebuild.KnotInternals;
import dev.moon.hotwire.redefine.EarlyCasts;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.OpenFinals;
import dev.moon.hotwire.redefine.OpenGameClasses;
import dev.moon.hotwire.redefine.PassThroughMarks;
import dev.moon.hotwire.redefine.SiteCache;
import dev.moon.hotwire.redefine.SiteCode;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.report.HotwireLog;
import dev.moon.hotwire.report.StartTimes;
import dev.moon.hotwire.report.StartWatch;
import dev.moon.hotwire.telemetry.UnclosedGame;
import dev.moon.hotwire.update.CopyNamesInConfigs;
import dev.moon.hotwire.update.UpdateFolders;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyDefinitions implements PreLaunchEntrypoint {
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyDefinitions.class);
    private static final long SITES_CAP = 24L << 20;

    private static @Nullable Early early;

    @Override
    public void onPreLaunch() {
        if (!LaunchSupport.isFabricOwn()) {
            return;
        }

        if (CrashedStartsPlugin.decideNow()) {
            StartWatch.begin(FabricLoader.getInstance().getGameDir(), StartLoadCheck::isLoaded);
            return;
        }
        if (Flags.CRASH_AT_START.equals("prelaunch")) {
            throw new IllegalStateException("a pre-launch crashed on purpose for a test");
        }
        try {
            FabricLoader fabric = FabricLoader.getInstance();
            Path game = fabric.getGameDir();

            WalkCompiles.keepOwn(game.resolve("hotwire"));
            long fixing = System.nanoTime();
            CopyNamesInConfigs.fixAfterCopies(UpdateFolders.ofMods(ModsFolder.find(fabric)).liveCopies(),
                    List.of(game.resolve("config"), game.resolve("oneconfig")));
            StartTimes.add("pre-launch: settings files after a live copy", fixing);
            StartWatch.begin(FabricLoader.getInstance().getGameDir(), StartLoadCheck::isLoaded);
            UnclosedGame.readLastGame(game.resolve("hotwire/unclosed.json"));
            StartRevert.listen();
            LostHooks.listen();
            StartTimes.mark("Hotwire's pre-launch begins");
            long began = System.nanoTime();
            makeOnce(true);
            StartTimes.add("pre-launch", began);
            StartTimes.mark("Hotwire's pre-launch ends");
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] the pre-launch failed", e);
            failure = String.valueOf(e);
        }
    }

    static HotwireSettings readSettings(FabricLoader loader) {
        Path answers = loader.isModLoaded("hotwire-harness") || Flags.CACHE_FOLDER != null ? null
                : CacheLimit.findCacheFolder().resolveSibling("answers.json");
        return new HotwireSettings(loader.getConfigDir().resolve("hotwire/settings.json"), answers);
    }

    private static volatile @Nullable String failure;

    private static void readEarly() {
        try {
            KnotInternals knot = KnotInternals.bind();
            Fields.readEarlyWith(name -> knot.findLoadedClass(name) != null, LoadedClassBytes::findDefinedEarly,
                    knot::findLoadedNamed);
        } catch (IllegalStateException e) {
            LOGGER.debug("[Hotwire] the game's classes are read by reflection until the engine starts: {}",
                    e.toString());
        }
    }

    static @Nullable String findFailure() {
        return failure;
    }

    static Early get() {
        return makeOnce(false);
    }

    private static synchronized Early makeOnce(boolean watching) {
        Early made = early;
        if (made == null) {
            made = make(watching);
            early = made;
        }
        return made;
    }

    private static Early make(boolean watching) {
        FabricLoader loader = FabricLoader.getInstance();
        HotwireLog.install(loader.getGameDir().resolve("hotwire").resolve("logs"));

        if (watching && DevSetups.get().inSetup()) {
            DevSession.takeEarlySources(DevSetups.getBuildFolder());
        }

        HotwireSettings settings = readSettings(loader);
        if (Flags.LITE && settings.getSessionsUnused() >= EngineStart.SESSIONS_UNUSED) {
            TripwireSites.skipArmAtLoad();
            LOGGER.info("[Hotwire] not used in the last {} sessions: mods' classes load as they are, and a mod's"
                    + " first off wires them", EngineStart.SESSIONS_UNUSED);
        }
        Early watched = null;
        if (watching) {
            if (Flags.findGuards() == null && settings.isRebuildEverySwitch(loader.isDevelopmentEnvironment())) {
                System.setProperty("hotwire.guards", "false");
            }
            watched = watch(loader, settings);
        }

        return watched != null ? watched : new Early(null, null, settings, EarlyModsReader.start(loader, settings));
    }

    @SuppressWarnings("ReferenceEquality")
    private static @Nullable Early watch(FabricLoader fabric, HotwireSettings settings) {
        ClassLoader game = EarlyDefinitions.class.getClassLoader();

        Early reached = null;
        try {
            long reach = System.nanoTime();
            Instrumentation found = EarlyPart.reachJvm(fabric);
            StartTimes.add("pre-launch: reach the JVM", reach);

            Set<String> fixed = EarlyMixinOwners.findFixedMods();
            HandlerGuards.leaveHandlersEarly(fixed, EarlyMixinOwners.readOwners(fixed));

            HandlerGuards.readOriginalsWith(name -> {
                URL place = game.getResource(name + ".class");
                if (place == null) {
                    return null;
                }
                try (InputStream in = place.openStream()) {
                    return in.readAllBytes();
                } catch (IOException e) {
                    return null;
                }
            });

            HandlerGuards.readOriginalSumsWith(name -> {
                URL place = game.getResource(name + ".class");
                if (place == null) {
                    return 0;
                }
                try {
                    if (place.openConnection() instanceof JarURLConnection inJar) {
                        JarEntry entry = inJar.getJarEntry();
                        if (entry != null && entry.getCrc() >= 0 && entry.getSize() >= 0) {
                            return HandlerGuards.sumOfShipped(entry.getCrc(), entry.getSize());
                        }
                    }
                } catch (IOException | RuntimeException e) {
                }
                return HandlerGuards.getUnknownSum();
            });
            ClassFileTransformer watcher = new ClassFileTransformer() {
                @Override
                public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
                        @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
                    if (name == null || redefining != null || loader != game) {
                        return null;
                    }

                    long began = System.nanoTime();
                    byte[] made = HandlerGuards.ENABLED ? SiteCache.rewrite(name, bytes) : null;
                    if (made != null) {
                        StartTimes.add("early watcher: handler sites", began);
                    }
                    long sited = System.nanoTime();
                    String mod = HandlerGuards.ENABLED && TripwireSites.isArmedAtLoad()
                            ? TripwireSites.findModOfClass(name) : null;

                    byte[] armedOnly = null;
                    if (mod != null) {
                        try {
                            byte[] armed = TripwireSites.arm(name, made == null ? bytes : made, mod);
                            if (armed != null) {
                                armedOnly = made == null ? armed : null;
                                made = armed;
                            }
                        } catch (RuntimeException | LinkageError | StackOverflowError e) {
                            LOGGER.debug("[Hotwire] {} loads without its mod's flag: {}", name, e.toString());
                        }
                    }
                    long rewritten = System.nanoTime();
                    if (mod != null) {
                        StartTimes.add("early watcher: mod flags", sited, rewritten);
                    }
                    StartTimes.add("early watcher: call sites", began, rewritten);
                    if (made != null) {
                        StartTimes.add("early watcher: call sites, classes given sites", began, rewritten);
                    }
                    byte[] asked = EarlyCasts.bridge(name, made == null ? bytes : made);
                    long recording = System.nanoTime();
                    if (asked != null) {
                        made = asked;
                        StartTimes.add("early watcher: questions of a Class bridged", rewritten, recording);
                    }
                    byte[] recorded = made == null ? bytes : made;
                    boolean written = (armedOnly != null && armedOnly == recorded && mod != null)
                            ? LoadedClassBytes.recordArmedInGame(name, bytes, recorded, mod, loader)
                            : LoadedClassBytes.recordDefinedInGame(name, recorded, loader);
                    StartTimes.add("early watcher: keep the bytes", recording);
                    StartTimes.addBytes("early watcher: keep the bytes", written ? recorded.length : 0);

                    byte[] unmarked = PassThroughMarks.stripLoaded(name, recorded);
                    return unmarked == null ? made : unmarked;
                }
            };

            OpenFinals.readFrom(CacheLimit.findCacheFolder().resolve("open-finals.txt"));
            found.addTransformer(new OpenGameClasses(game));
            TripwireSites.prepare();
            found.addTransformer(watcher);
            readEarly();
            reached = new Early(found, watcher, settings, EarlyModsReader.start(fabric, settings));
            GameClassIndex.begin(found, game);
            if (HandlerGuards.ENABLED && !DevSetups.get().inSetup() && game.getParent() instanceof URLClassLoader jars
                    && Flags.SITE_CACHE) {
                Thread.ofPlatform().daemon().name("hotwire-sites-open").start(() -> openSites(jars.getURLs()));
            }
        } catch (JvmAccessException | RuntimeException | LinkageError e) {
            LOGGER.debug("[Hotwire] classes are not kept from the start: {}", e.toString());
        } finally {
            EarlyFlags.end();
        }
        return reached;
    }

    private static void openSites(URL[] path) {
        try {
            CacheKey.Builder stamp = CacheKey.of("the loader's jars");

            Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();

            List<String> told = new ArrayList<>();

            Set<Path> own = findOwnJars();
            Path folder = CacheLimit.findCacheFolder().resolve("sites");
            long code = findSiteCode(own, folder.resolve("sites.code"));
            stamp.add(code);
            told.add("Hotwire's site code " + Long.toHexString(code));
            for (URL url : path) {
                Path jar = Path.of(url.toURI()).toAbsolutePath().normalize();
                if (jar.startsWith(temp) || own.contains(jar)) {
                    continue;
                }
                BasicFileAttributes file = Files.readAttributes(jar, BasicFileAttributes.class);
                if (!file.isRegularFile()) {
                    return;
                }
                long content;
                try {
                    content = ZipBytes.findDirectoryCrc(jar);
                } catch (IOException e) {
                    content = file.lastModifiedTime().toMillis();
                }
                stamp.add(file.size()).add(content);
                told.add(jar.getFileName() + " " + file.size() + " " + Long.toHexString(content));
            }
            tellChanged(folder.resolve("sites.jars"), told);
            SiteCache.open(CacheStore.open(folder, "sites", SITES_CAP), stamp.build(), code,
                    folder.resolve("sites.distrust"));
        } catch (IOException | URISyntaxException | RuntimeException e) {
            LOGGER.debug("[Hotwire] call sites are made as classes load: {}", e.toString());
        }
    }

    private static long findSiteCode(Set<Path> own, Path file) throws IOException {
        StringBuilder holds = new StringBuilder("1");
        for (Path jar : new TreeSet<>(own)) {
            if (!Files.isRegularFile(jar)) {
                return hashSiteCode();
            }
            holds.append(' ').append(Files.size(jar)).append(' ').append(ZipBytes.findDirectoryCrc(jar));
        }
        List<String> kept = Files.isRegularFile(file) ? Files.readAllLines(file) : List.of();
        if (kept.size() == 2 && kept.getFirst().contentEquals(holds) && kept.getLast().matches("[0-9a-f]{1,16}")) {
            return Long.parseUnsignedLong(kept.getLast(), 16);
        }
        long code = hashSiteCode();
        Files.createDirectories(file.getParent());
        AtomicFiles.write(file, (holds + "\n" + Long.toHexString(code)).getBytes(StandardCharsets.UTF_8));
        return code;
    }

    private static long hashSiteCode() {
        ClassLoader game = EarlyDefinitions.class.getClassLoader();
        return SiteCode.hash(name -> {
            try (InputStream in = game.getResourceAsStream(name + ".class")) {
                return in == null ? null : in.readAllBytes();
            } catch (IOException e) {
                return null;
            }
        });
    }

    private static Set<Path> findOwnJars() {
        Set<Path> own = new HashSet<>();
        Deque<ModContainer> next = new ArrayDeque<>();
        FabricLoader.getInstance().getModContainer("hotwire").ifPresent(next::add);
        while (!next.isEmpty()) {
            ModContainer mod = next.poll();
            next.addAll(mod.getContainedMods());
            if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                mod.getOrigin().getPaths().forEach(jar -> own.add(jar.toAbsolutePath().normalize()));
            }
            for (Path root : ModRoots.of(mod)) {
                Path jar = Owners.findJarOf(root);
                if (jar != null) {
                    own.add(jar);
                }
            }
        }

        Path part = ReleasePart.findPath();
        if (part != null) {
            own.add(part.toAbsolutePath().normalize());
        }
        return own;
    }

    private static void tellChanged(Path file, List<String> jars) throws IOException {
        List<String> before = Files.isRegularFile(file) ? Files.readAllLines(file) : List.of();
        if (before.equals(jars)) {
            return;
        }
        List<String> changed = new ArrayList<>(jars);
        changed.removeAll(before);
        if (!before.isEmpty()) {
            LOGGER.info("[Hotwire] call sites are checked again for {} jars new or changed since the last start: {}",
                    changed.size(), changed.subList(0, Math.min(5, changed.size())));
        }
        Files.createDirectories(file.getParent());
        AtomicFiles.write(file, String.join("\n", jars).getBytes(StandardCharsets.UTF_8));
    }

    static void stop(Early made) {
        Instrumentation found = made.instrumentation();
        ClassFileTransformer watcher = made.watcher();
        if (found != null && watcher != null) {
            found.removeTransformer(watcher);
        }
        SiteCache.finish();
    }
}
