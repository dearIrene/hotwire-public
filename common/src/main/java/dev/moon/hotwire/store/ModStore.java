package dev.moon.hotwire.store;

import dev.moon.hotwire.engine.CacheLimit;
import dev.moon.hotwire.engine.InstalledMods;
import dev.moon.hotwire.engine.JarProcessors;
import dev.moon.hotwire.engine.LoadedMods;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.ModJarException;
import dev.moon.hotwire.jar.ModJarReader;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.modrinth.Channel;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreCache;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.ImageDecoder;
import dev.moon.hotwire.update.UpdateOffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModStore.class);
    private static final String LOADER = "fabric";

    private final UpdateCheck check;
    private final StoreModel model;
    private final StoreIconLoader icons;
    private final String gameVersion;
    private final Path downloads;

    public ModStore(InstalledMods installed, UpdateCheck check, Function<String, Canvas.@Nullable Image> icons,
            ImageDecoder decoder) {
        this.check = check;
        Path game = FabricLoader.getInstance().getGameDir();
        this.gameVersion = findVersionOf("minecraft");
        ModrinthClient client = LoadedMods.makeStoreClient();
        StoreCache cache = new StoreCache(CacheLimit.findStoreFolder().resolve("answers"),
                (long) CacheLimit.readStore() << 20);

        Predicate<String> has = id -> !installed.isDeleted(id) && (installed.isInstalled(id)
                || FabricLoader.getInstance().isModLoaded(id));
        this.model = new StoreModel(client, cache, id -> has.test(id) || has.test(id.replace('-', '_')), () -> { });
        this.icons = new StoreIconLoader(this.model, cache, project -> {
            String id = check.getIdByProject().get(project);
            return id == null ? null : icons.apply(id);
        }, decoder);
        this.downloads = game.resolve("hotwire").resolve("store");
    }

    public StoreModel getModel() {
        return this.model;
    }

    public StoreIconLoader getIcons() {
        return this.icons;
    }

    public String getGameVersion() {
        return this.gameVersion;
    }

    public String getLoader() {
        return LOADER;
    }

    public void checkInstalled() {
        if (!this.updateChecks.getAsBoolean()) {
            Thread.ofPlatform().name("hotwire-naming").daemon().start(() -> {
                try {
                    this.check.nameInstalledNow();
                } finally {
                    this.model.run(() -> {
                        try {
                            this.model.setInstalledHashes(this.check.getNamedHashes());
                            this.model.setInstalled(this.check.getNamedProjects(), Map.of());
                        } finally {
                            this.installedKnown.complete(null);
                        }
                    });
                }
            });
            return;
        }
        this.check.start(offers -> this.model.run(() -> {
            try {
                Map<String, ModrinthClient.Version> updates = new HashMap<>();
                for (UpdateOffer offer : offers) {
                    updates.put(offer.projectId(), new ModrinthClient.Version(offer.versionId(), offer.projectId(),
                            offer.newVersion(), offer.newVersion(), offer.fileName(), offer.url(), offer.sha512(),
                            offer.size(), List.of(), offer.requiredProjects(), offer.changelog()));
                }
                this.model.setInstalledHashes(this.check.getInstalledHashes());
                this.model.setInstalled(this.check.getInstalledProjects(), updates);
            } finally {
                this.installedKnown.complete(null);
            }
        }));
    }

    private BooleanSupplier updateChecks = () -> true;

    public void setUpdateChecks(BooleanSupplier on) {
        this.updateChecks = on;
    }

    private final CompletableFuture<Void> installedKnown = new CompletableFuture<>();

    public void awaitInstalledKnown() {
        try {
            this.installedKnown.get(INSTALLED_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.info("[Hotwire] the store's search goes on without the check of the installed mods: {}",
                    e.toString());
        }
    }

    private static final int INSTALLED_WAIT_SECONDS = 15;

    public void fetch(String projectId, String versionId, String title, BiConsumer<List<Path>, List<String>> onJars,
            Consumer<String> onFailure) {
        this.fetch(projectId, versionId, title, onJars, onFailure, false);
    }

    public void fetch(String projectId, String versionId, String title, BiConsumer<List<Path>, List<String>> onJars,
            Consumer<String> onFailure, boolean own) {
        Game client = Games.getNow();
        ModrinthClient asking = own ? this.model.getClient().asOwn() : this.model.getClient();

        Thread.ofPlatform().name("hotwire-store-fetch").daemon().start(Downloads.findMarks().carry(() -> {
            List<ModrinthClient.Version> versions;
            try {
                versions = asking.findVersions(ModrinthClient.Kind.MOD, projectId);
            } catch (IOException | RuntimeException e) {
                String why = Lang.get("hotwire.store.failed", e.getMessage());
                client.runOnGame(() -> onFailure.accept(why));
                return;
            }

            ModrinthClient.Version wanted = versions.isEmpty() ? null : versionId.isEmpty() ? Channel.pick(versions)
                    : versions.stream().filter(version -> version.id().equals(versionId)).findFirst().orElse(null);
            if (wanted == null) {
                String why = Lang.get("hotwire.store.no_version", title);
                client.runOnGame(() -> onFailure.accept(why));
                return;
            }
            if (!versionId.isEmpty() && !wanted.id().equals(versions.getFirst().id())) {
                LOGGER.info("[Hotwire] {} {} is the version the player picked; the newest is {}", title,
                        wanted.number(), versions.getFirst().number());
            }
            this.fetchFor(wanted, title, onJars, onFailure, asking);
        }));
    }

    private void fetchFor(ModrinthClient.Version wanted, String title,
            BiConsumer<List<Path>, List<String>> onJars, Consumer<String> onFailure, ModrinthClient asking) {
        Game client = Games.getNow();
        try {
            List<ModrinthClient.Version> all = new ArrayList<>(findNeeded(wanted,
                    new HashSet<>(Set.of(wanted.projectId())),
                    (needed, named) -> this.findNewestNeeded(asking, needed, named)));
            all.add(wanted);
            List<Path> fetched = new ArrayList<>(this.fetchAll(all));
            List<String> projects = new ArrayList<>(all.stream().map(ModrinthClient.Version::projectId).toList());
            this.fetchUnlisted(fetched, projects, asking);
            List<Path> jars = fetched.stream().map(JarProcessors::process).toList();
            client.runOnGame(() -> onJars.accept(jars, projects));
        } catch (Downloads.DownloadStop e) {
            LOGGER.info("[Hotwire] the download of {} was stopped", title);
            client.runOnGame(() -> onFailure.accept(""));
        } catch (IOException | RuntimeException e) {
            LOGGER.info("[Hotwire] the store could not get {}: {}", title, e.toString());
            client.runOnGame(() -> onFailure.accept(Lang.get("hotwire.store.download_failed", title,
                    e.getMessage())));
        }
    }

    private void fetchUnlisted(List<Path> jars, List<String> projects, ModrinthClient asking) throws IOException {
        List<Path> asked = jars;
        Set<String> tried = new HashSet<>();
        for (int round = 0; round < MOST_UNLISTED_ROUNDS && !asked.isEmpty(); round++) {
            List<ModJar> read = new ArrayList<>();
            for (Path jar : jars) {
                try {
                    read.add(ModJarReader.read(jar));
                } catch (ModJarException e) {
                    LOGGER.debug("[Hotwire] {} could not be read for what it requires: {}", jar.getFileName(),
                            e.toString());
                }
            }
            List<ModrinthClient.Version> found = new ArrayList<>();
            for (String id : findUnlistedNeeds(read, id -> FabricLoader.getInstance().isModLoaded(id)
                    || this.model.isInstalledProject(id))) {
                if (!tried.add(id)) {
                    continue;
                }
                try {
                    List<ModrinthClient.Version> versions = asking.findVersions(ModrinthClient.Kind.MOD,
                            asking.findProject(id).id());
                    if (!versions.isEmpty()) {
                        found.add(pickNeeded(versions, null));
                    }
                } catch (IOException e) {
                    LOGGER.info("[Hotwire] {} is required by a jar and not found on Modrinth by that id: {}", id,
                            e.toString());
                }
            }
            List<Path> fetched = found.isEmpty() ? List.of() : this.fetchAll(found);
            List<Path> matching = new ArrayList<>();
            for (int i = 0; i < fetched.size(); i++) {
                ModManifest manifest = JarLookup.findManifest(fetched.get(i));
                if (manifest != null && (tried.contains(manifest.id())
                        || manifest.provides().stream().anyMatch(tried::contains))) {
                    matching.add(fetched.get(i));
                    jars.add(0, fetched.get(i));
                    projects.add(0, found.get(i).projectId());
                    LOGGER.info("[Hotwire] {} came with the add: a jar requires it and its listing does not say so",
                            manifest.name());
                } else {
                    Files.deleteIfExists(fetched.get(i));
                }
            }
            asked = matching;
        }
    }

    private static final int MOST_UNLISTED_ROUNDS = 3;

    static Set<String> findUnlistedNeeds(List<ModJar> jars, Predicate<String> present) {
        Set<String> have = new HashSet<>();
        List<ModJar> walk = new ArrayList<>(jars);
        for (int i = 0; i < walk.size(); i++) {
            ModJar jar = walk.get(i);
            have.add(jar.manifest().id());
            have.addAll(jar.manifest().provides());
            walk.addAll(jar.nested());
        }
        Set<String> needed = new TreeSet<>();
        for (ModJar jar : walk) {
            for (String id : jar.manifest().getRelation(ModManifest.Relation.DEPENDS).keySet()) {
                if (!have.contains(id) && !present.test(id)) {
                    needed.add(id);
                }
            }
        }
        return needed;
    }

    interface NeedLookup {
        List<ModrinthClient.Version> find(String projectId, @Nullable String versionId) throws IOException;
    }

    static List<ModrinthClient.Version> findNeeded(ModrinthClient.Version version, Set<String> seen,
            NeedLookup lookup) throws IOException {
        List<Callable<List<ModrinthClient.Version>>> asks = new ArrayList<>();
        for (String needed : version.requiredProjects()) {
            if (!seen.contains(needed)) {
                asks.add(() -> lookup.find(needed, version.requiredVersions().get(needed)));
            }
        }
        List<ModrinthClient.Version> out = new ArrayList<>();

        for (ModrinthClient.Version newest : runAtOnce(asks).stream().flatMap(List::stream).toList()) {
            if (seen.add(newest.projectId())) {
                out.addAll(findNeeded(newest, seen, lookup));
                out.add(newest);
            }
        }
        return out;
    }

    static ModrinthClient.Version pickNeeded(List<ModrinthClient.Version> versions, @Nullable String named) {
        Optional<ModrinthClient.Version> asked = versions.stream().filter(version -> version.id().equals(named))
                .findFirst();
        if (asked.isPresent()) {
            return asked.get();
        }
        ModrinthClient.Version newest = versions.getFirst();
        for (String kind : List.of("release", "beta")) {
            Optional<ModrinthClient.Version> steady = versions.stream().filter(version -> version.type().equals(kind))
                    .findFirst();
            if (steady.isPresent() && !isStale(steady.get(), newest)) {
                return steady.get();
            }
        }
        return newest;
    }

    static final Duration STALE = Duration.ofDays(60);

    private static boolean isStale(ModrinthClient.Version version, ModrinthClient.Version newest) {
        try {
            return Duration.between(Instant.parse(version.published()), Instant.parse(newest.published()))
                    .compareTo(STALE) > 0;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private List<ModrinthClient.Version> findNewestNeeded(ModrinthClient asking, String needed,
            @Nullable String named) throws IOException {
        if (this.model.isInstalledProject(needed)
                || this.model.isInstalledProject(this.model.getClient().findProject(needed).slug())) {
            return List.of();
        }
        List<ModrinthClient.Version> versions = asking.findVersions(ModrinthClient.Kind.MOD, needed);
        if (!versions.isEmpty()) {
            return List.of(pickNeeded(versions, named));
        }
        if (!asking.isForThisLoader(needed)) {
            return List.of();
        }
        throw new IOException(Lang.get("hotwire.store.needs_no_version",
                this.model.getClient().findProject(needed).title()));
    }

    private static <T> List<T> runAtOnce(List<Callable<T>> tasks) throws IOException {
        List<Future<T>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newThreadPerTaskExecutor(Thread.ofPlatform().name("hotwire-fetch-", 0)
                .daemon().factory())) {
            Downloads.Marks marks = Downloads.findMarks();
            tasks.forEach(task -> futures.add(pool.submit(marks.carry(task))));
        }
        List<T> out = new ArrayList<>();
        for (Future<T> future : futures) {
            try {
                out.add(future.get());
            } catch (ExecutionException e) {
                throw e.getCause() instanceof IOException failed ? failed : new IOException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
        return out;
    }

    private List<Path> fetchAll(List<ModrinthClient.Version> versions) throws IOException {
        Downloads downloads = this.model.getDownloads();
        List<Callable<Path>> fetches = new ArrayList<>();
        List<Integer> jobs = new ArrayList<>();
        for (ModrinthClient.Version version : versions) {
            int job = downloads.begin(version.fileName(), version.size());
            jobs.add(job);
            fetches.add(() -> {
                try {
                    return this.fetchJar(version, job);
                } catch (Downloads.DownloadStop e) {
                    jobs.forEach(Downloads::stop);
                    throw e;
                }
            });
        }
        return runAtOnce(fetches);
    }

    private Path fetchJar(ModrinthClient.Version version, int job) throws IOException {
        Downloads downloads = this.model.getDownloads();
        downloads.start(job);
        try {
            Path jar = version.resolveIn(this.downloads);
            Files.createDirectories(jar.getParent());
            this.model.getClient().fetchTo(version, jar, downloads.findFeed(job));
            PrismIndex.follow(version);
            downloads.end(job, true);
            return jar;
        } catch (IOException | RuntimeException e) {
            downloads.end(job, false);
            throw e;
        }
    }

    private static String findVersionOf(String id) {
        return LoadedMods.findVersion(id, "unknown");
    }
}
