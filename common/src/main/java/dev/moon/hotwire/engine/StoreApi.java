package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.api.Reason;
import dev.moon.hotwire.api.StoreCategory;
import dev.moon.hotwire.api.StoreDownload;
import dev.moon.hotwire.api.StoreKind;
import dev.moon.hotwire.api.StoreMod;
import dev.moon.hotwire.api.StorePackState;
import dev.moon.hotwire.api.StorePage;
import dev.moon.hotwire.api.StoreProject;
import dev.moon.hotwire.api.StoreQuery;
import dev.moon.hotwire.api.StoreVersion;
import dev.moon.hotwire.api.SwitchResult;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.modrinth.CachedAsks;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreCategories;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.store.ModStore;
import dev.moon.hotwire.switching.Waits;
import dev.moon.hotwire.ui.AddMode;
import dev.moon.hotwire.ui.Lang;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class StoreApi {
    private static final Logger LOGGER = LoggerFactory.getLogger(StoreApi.class);
    private static final int PAGE = 20;

    private static final Executor ASK = run -> Thread.ofPlatform().name("hotwire-api-store").daemon().start(run);

    private static final Downloads SAVES = new Downloads();

    private static final Map<String, String> IDS = new ConcurrentHashMap<>();
    private static volatile @Nullable ModrinthClient client;

    private StoreApi() {
    }

    private static ModrinthClient getClient() {
        ModrinthClient made = client;
        if (made == null) {
            made = LoadedMods.makeStoreClient();
            client = made;
        }
        return made;
    }

    static ModrinthClient.Kind toKind(StoreKind kind) {
        return ModrinthClient.Kind.valueOf(kind.name());
    }

    private interface ClientCall<T> {
        T run(ModrinthClient made) throws IOException;
    }

    private interface IoSupplier<T> {
        T get() throws IOException;
    }

    private static <T> T askBrowsing(StoreQuery query, ClientCall<T> ask) throws IOException {
        ModrinthClient shared = getClient();
        ModrinthClient made = shared.asBrowsing(query.loader().isEmpty() ? shared.getLoader() : query.loader(),
                query.gameVersion().isEmpty() ? shared.getGameVersion() : query.gameVersion());

        ModStore store = findStore();
        made.setHiddenCategories(store == null ? List.of() : store.getModel().getHiddenCategories());
        return ask.run(made);
    }

    private static <T> CompletableFuture<T> ask(IoSupplier<T> work) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return work.get();
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, ASK);
    }

    static @Nullable ModStore findStore() {
        HotwireEngine engine = EngineApi.findEngine();
        if (engine == null) {
            return null;
        }
        ModStore made = engine.getStore();
        return made != null ? made : CompletableFuture.supplyAsync(engine::findStore, Games.getNow()::runOnGame).join();
    }

    private static @Nullable CachedAsks findAsks(@Nullable ModStore store) {
        return store == null ? null : new CachedAsks(store.getModel().getCache());
    }

    private static @Nullable ModStore findStoreIfMade() {
        HotwireEngine engine = EngineApi.findEngine();
        return engine == null ? null : engine.getStore();
    }

    static CompletableFuture<StorePage> search(StoreQuery query) {
        return ask(() -> {
            ModStore store = findStore();
            if (store != null) {
                store.awaitInstalledKnown();
            }
            CachedAsks asks = findAsks(store);
            ModrinthClient.Search found = askBrowsing(query, made -> asks == null
                    ? made.search(toKind(query.kind()), query.words(), query.category(), Math.max(0, query.offset()),
                    PAGE) : asks.search(made, toKind(query.kind()), query.words(), query.category(),
                    Math.max(0, query.offset()), PAGE));
            StoreModel model = store == null ? null : store.getModel();
            found.hits().forEach(hit -> IDS.put(hit.slug(), hit.projectId()));
            return new StorePage(found.hits().stream().map(hit -> new StoreMod(hit.projectId(), hit.slug(),
                    hit.title(), hit.description(), hit.author(), hit.downloads(), hit.iconUrl(), hit.categories(),
                    model != null && (model.isInstalledProject(hit.projectId())
                            || model.isInstalledProject(hit.slug())),
                    model != null && model.getUpdates().containsKey(hit.projectId()),
                    model != null && model.isQueuedProject(hit.projectId()))).toList(), found.total());
        });
    }

    static List<StoreCategory> getCategories(StoreKind kind) {
        return StoreCategories.of(toKind(kind)).stream().map(group -> new StoreCategory(group.name(),
                group.parts())).toList();
    }

    static CompletableFuture<List<String>> findGameVersions() {
        return ask(() -> {
            CachedAsks asks = findAsks(findStore());
            return asks == null ? getClient().findGameVersions() : asks.findGameVersions(getClient());
        });
    }

    static CompletableFuture<Optional<StoreProject>> findProject(StoreQuery browsing, String idOrSlug) {
        return ask(() -> {
            CachedAsks asks = findAsks(findStore());
            ModrinthClient.Project project;
            try {
                project = asks == null ? getClient().findProject(idOrSlug) : asks.findProject(getClient(), idOrSlug);
            } catch (ModrinthClient.MissingException e) {
                return Optional.empty();
            }
            List<StoreVersion> versions = askBrowsing(browsing, made -> asks == null
                    ? made.findVersions(toKind(browsing.kind()), project.id())
                    : asks.findVersions(made, toKind(browsing.kind()), project.id())).stream()
                    .map(version -> new StoreVersion(version.id(), version.number(), version.name(), version.size(),
                            version.gameVersions(), version.requiredProjects(), version.changelog())).toList();
            IDS.put(project.slug(), project.id());
            return Optional.of(new StoreProject(project.id(), project.slug(), project.title(), project.description(),
                    project.body(), project.iconUrl(), project.downloads(), project.followers(), project.license(),
                    project.sourceUrl(), versions));
        });
    }

    static List<StoreDownload> getDownloads() {
        return Downloads.snapshotAll().stream().map(job -> new StoreDownload(job.name(), job.done(), job.total(),
                job.isOver(), job.state() == Downloads.State.DONE, job.id(),
                StoreDownload.State.valueOf(job.state().name()), Downloads.findTag(job.id()))).toList();
    }

    static StorePackState findPackState(StoreKind kind, String idOrSlug) {
        ModStore store = findStoreIfMade();
        return store == null || kind == StoreKind.MOD ? StorePackState.MISSING : StorePackState.valueOf(
                store.getModel().getPacks().find(toKind(kind), IDS.getOrDefault(idOrSlug, idOrSlug)).name());
    }

    static CompletableFuture<SwitchResult> togglePack(StoreKind kind, String idOrSlug, Waits waits) {
        ModStore store = findStoreIfMade();
        if (store == null || kind == StoreKind.MOD) {
            return CompletableFuture.completedFuture(SwitchResult.ofRefusal(store == null ? Reason.NOT_READY
                    : Reason.REFUSED, Lang.get(store == null ? "hotwire.api.starting" : "hotwire.api.pack.unchanged",
                            idOrSlug)));
        }
        String id = IDS.getOrDefault(idOrSlug, idOrSlug);
        return CompletableFuture.completedFuture(store).thenComposeAsync(made -> switchPack(made.getModel().getPacks(),
                toKind(kind), id, idOrSlug, waits), Games.getNow()::runOnGame);
    }

    static CompletableFuture<SwitchResult> switchPack(StoreModel.Packs packs, ModrinthClient.Kind kind, String id,
            String asked, Waits waits) {
        StoreModel.PackState before = packs.find(kind, id);
        if (before != StoreModel.PackState.ON && before != StoreModel.PackState.OFF) {
            return CompletableFuture.completedFuture(SwitchResult.ofRefusal(Reason.REFUSED,
                    Lang.get(before == StoreModel.PackState.NEEDS_WORLD ? "hotwire.store.pack.needs_world"
                            : "hotwire.api.pack.unchanged", asked)));
        }
        CompletableFuture<StoreModel.PackEnd> switched = packs.toggle(kind, id);

        return waits.awaitTrue(() -> switched.isDone() || packs.find(kind, id) == StoreModel.PackState.NEEDS_WORLD)
                .thenApply(any -> {
                    StoreModel.PackEnd end = switched.getNow(null);
                    return end == null ? SwitchResult.ofRefusal(Reason.REFUSED,
                            Lang.get("hotwire.store.pack.needs_world")) : toResult(end);
                });
    }

    static SwitchResult toResult(StoreModel.PackEnd end) {
        return new SwitchResult(end.ok() ? SwitchResult.Kind.DONE : SwitchResult.Kind.FAILED, List.of(), end.said());
    }

    static CompletableFuture<SwitchResult> addPack(StoreKind kind, Path file) {
        return CompletableFuture.completedFuture(file).thenComposeAsync(any -> {
            HotwireEngine engine = EngineApi.findEngine();
            CompletableFuture<StoreModel.PackEnd> added = engine == null || kind == StoreKind.MOD ? null
                    : engine.addPack(toKind(kind), file);
            return added == null ? CompletableFuture.completedFuture(SwitchResult.ofRefusal(Reason.REFUSED,
                    Lang.get("hotwire.api.pack.other_kind", String.valueOf(file.getFileName()))))
                    : added.thenApply(StoreApi::toResult);
        }, Games.getNow()::runOnGame);
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static CompletableFuture<SwitchResult> fetchPack(StoreKind kind, String idOrSlug, String versionId, Waits waits) {
        CompletableFuture<SwitchResult> ended = new CompletableFuture<>();
        findProject(new StoreQuery(kind, "", "", 0, "", ""), idOrSlug).whenComplete((found, failure) -> {
            if (failure != null) {
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                ended.complete(new SwitchResult(SwitchResult.Kind.FAILED, List.of(), Lang.get(
                        "hotwire.store.download_failed", idOrSlug, String.valueOf(cause.getMessage()))));
                return;
            }
            ModStore store = found.isPresent() && kind != StoreKind.MOD ? findStore() : null;
            if (store == null) {
                ended.complete(SwitchResult.ofRefusal(Reason.REFUSED, Lang.get("hotwire.api.add.not_found",
                        idOrSlug)));
                return;
            }
            StoreProject project = found.get();
            StoreModel.Packs packs = store.getModel().getPacks();
            Game game = Games.getNow();
            game.runOnGame(() -> {
                Downloads.markNextQuiet();
                packs.fetch(toKind(kind), project.id(), versionId, project.name());
                waits.awaitTrue(() -> packs.find(toKind(kind), project.id()) != StoreModel.PackState.DOWNLOADING)
                        .thenRun(() -> game.runOnGame(() -> ended.complete(switch (packs.find(toKind(kind),
                                project.id())) {
                            case ON, OFF -> new SwitchResult(SwitchResult.Kind.DONE, List.of(),
                                    Lang.get("hotwire.store.pack.downloaded", project.name()));
                            case NEEDS_WORLD -> SwitchResult.ofRefusal(Reason.REFUSED,
                                    Lang.get("hotwire.store.pack.needs_world"));
                            default -> new SwitchResult(SwitchResult.Kind.FAILED, List.of(),
                                    Lang.get("hotwire.api.pack.not_fetched", project.name()));
                        })));
            });
        });
        return ended;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static CompletableFuture<SwitchResult> queueForNextStart(String idOrSlug, String versionId) {
        CompletableFuture<SwitchResult> ended = new CompletableFuture<>();
        StoreApiAdd.fetchJars(idOrSlug, versionId).whenComplete((fetched, failure) -> {
            HotwireEngine engine = EngineApi.findEngine();
            if (failure != null || engine == null || fetched.jars().isEmpty()) {
                ended.complete(failure != null ? EngineApi.toFailure(failure)
                        : SwitchResult.ofRefusal(Reason.REFUSED, fetched.why()));
                return;
            }

            Games.getNow().runOnGame(() -> {
                List<CompletableFuture<ModAdder.Result>> each = new ArrayList<>();
                for (Path jar : fetched.jars()) {
                    CompletableFuture<ModAdder.Result> one = new CompletableFuture<>();
                    each.add(one);
                    engine.add(jar, AddMode.NEXT_START, one::complete);
                }
                CompletableFuture.allOf(each.toArray(CompletableFuture[]::new)).whenComplete((done, error) -> {
                    for (CompletableFuture<ModAdder.Result> one : each) {
                        ModAdder.Result result = one.getNow(null);
                        if (!(result instanceof ModAdder.Result.Queued)) {
                            ended.complete(result == null ? EngineApi.toFailure(error)
                                    : EngineApi.toResult(result));
                            return;
                        }
                    }
                    ended.complete(new SwitchResult(SwitchResult.Kind.DONE, List.of(),
                            Lang.get("hotwire.api.add.next_start", fetched.name())));
                });
            });
        });
        return ended;
    }

    static Path findDownloads() {
        return FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("downloads");
    }

    static void openDownloads() {
        Path folder = findDownloads();
        try {
            Files.createDirectories(folder);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the downloads folder {} could not be made: {}", folder, e.toString());

            HotwireEngine engine = EngineApi.findEngine();
            if (engine != null) {
                Games.getNow().runOnGame(() -> engine.showMessage(Lang.get("hotwire.failed", e), true));
            }
            return;
        }
        Games.getNow().runOnGame(() -> Games.getNow().openFolder(folder));
    }

    static CompletableFuture<SwitchResult> saveToDownloads(StoreQuery browsing, String idOrSlug, String versionId) {
        HotwireEngine engine = EngineApi.findEngine();
        String refused = engine == null ? Lang.get("hotwire.api.starting") : ApiConsent.findRefusal(engine, true);
        if (refused != null) {
            return CompletableFuture.completedFuture(SwitchResult.ofRefusal(Reason.REFUSED, refused));
        }
        Path folder = findDownloads();
        if (browsing.kind() == StoreKind.MOD && browsing.gameVersion().isEmpty() && browsing.loader().isEmpty()) {
            return StoreApiAdd.fetchJars(idOrSlug, versionId).thenApplyAsync(fetched -> fetched.jars().isEmpty()
                    ? SwitchResult.ofRefusal(Reason.REFUSED, fetched.why())
                    : copyInto(folder, fetched.name(), fetched.jars()), ASK);
        }
        return ask(() -> {
            CachedAsks asks = findAsks(findStore());
            String projectId = (asks == null ? getClient().findProject(idOrSlug)
                    : asks.findProject(getClient(), idOrSlug)).id();
            ModrinthClient.Version version = askBrowsing(browsing, made -> asks == null
                    ? made.findVersions(toKind(browsing.kind()), projectId)
                    : asks.findVersions(made, toKind(browsing.kind()), projectId)).stream()
                    .filter(one -> versionId.isEmpty() || one.id().equals(versionId)).findFirst()
                    .orElseThrow(() -> new IOException(Lang.get("hotwire.store.no_version", idOrSlug)));
            Files.createDirectories(folder);
            Path named = folder.resolve(version.fileName().replaceAll("[^A-Za-z0-9._+ -]", "_"));
            if (Files.exists(named) && FileHashes.findSha512(named).equals(version.sha512())) {
                return new SwitchResult(SwitchResult.Kind.DONE, List.of(), Lang.get("hotwire.store.saved", idOrSlug,
                        folder));
            }
            Runnable endQuiet = Downloads.beginQuiet();
            try {
                getClient().fetchTo(version, findFree(named), SAVES);
            } finally {
                endQuiet.run();
            }
            return new SwitchResult(SwitchResult.Kind.DONE, List.of(), Lang.get("hotwire.store.saved", idOrSlug,
                    folder));
        }).exceptionally(failure -> new SwitchResult(SwitchResult.Kind.FAILED, List.of(),
                String.valueOf(failure.getCause() == null ? failure.getMessage() : failure.getCause().getMessage())));
    }

    static Path findFree(Path named) {
        String name = String.valueOf(named.getFileName());
        int dot = name.lastIndexOf('.');
        Path free = named;
        for (int copy = 2; Files.exists(free); copy++) {
            free = named.resolveSibling(dot < 0 ? name + " (" + copy + ")"
                    : name.substring(0, dot) + " (" + copy + ")" + name.substring(dot));
        }
        return free;
    }

    private static SwitchResult copyInto(Path folder, String name, List<Path> jars) {
        try {
            Files.createDirectories(folder);
            for (Path jar : jars) {
                Path named = folder.resolve(jar.getFileName());
                if (!Files.exists(named) || Files.mismatch(named, jar) >= 0) {
                    AtomicFiles.copy(jar, findFree(named));
                }
            }
            return new SwitchResult(SwitchResult.Kind.DONE, List.of(), Lang.get("hotwire.store.saved", name, folder));
        } catch (IOException e) {
            return new SwitchResult(SwitchResult.Kind.FAILED, List.of(), Lang.get("hotwire.store.download_failed",
                    name, e.getMessage()));
        }
    }
}
