package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreCache;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.store.ModStore;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.ModScreen;
import dev.moon.hotwire.ui.StoreCacheView;
import dev.moon.hotwire.ui.pages.StorePage;
import dev.moon.hotwire.ui.widgets.IconSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;

final class StoreScreens {
    private final HotwireEngine engine;
    private final InstalledMods installed;
    private final StoreJars jars;
    private final IconSource icons;

    private final Set<String> fetching = new HashSet<>();

    private final Deque<Runnable> many = new ArrayDeque<>();
    private @Nullable ModStore store;
    private StoreModel.@Nullable Packs packs;

    StoreScreens(HotwireEngine engine, InstalledMods installed, StoreJars jars, IconSource icons) {
        this.engine = engine;
        this.installed = installed;
        this.icons = icons;
        this.jars = jars;
    }

    ModStore findStore() {
        ModStore made = this.store;
        if (made == null) {
            made = new ModStore(this.installed, this.jars.getCheck(), this.icons::of, this.icons);
            HotwireSettings settings = this.engine.getSettings();
            made.getModel().useHiddenCategories(settings.getStoreHidden(), settings::setStoreHidden);
            made.getModel().useLocal(settings.isStoreLocal(), settings::setStoreLocal, settings::isUpdateCheckOn);
            made.setUpdateChecks(settings::isUpdateCheckOn);
            made.checkInstalled();
            StoreModel.Packs packs = this.engine.units.makePacks(made.getModel().getClient(),
                    made.getModel().getDownloads(),
                    this.engine::showMessage);
            made.getModel().setPacks(packs);
            this.packs = packs;
            this.store = made;
        }
        made.getModel().open();
        return made;
    }

    StoreCacheView getCacheView() {
        return this.cacheView;
    }

    private final StoreCacheView cacheView = new StoreCacheView() {
        private static final long SIZES_READ_NANOS = 1_000_000_000L;
        private volatile Map<String, Long> sizes = Map.of();
        private volatile long sizesAt;
        private final AtomicBoolean reading = new AtomicBoolean();

        private volatile int clears;

        @Override
        public Map<String, Long> getSizes() {
            if ((this.sizesAt == 0 || System.nanoTime() - this.sizesAt > SIZES_READ_NANOS)
                    && this.reading.compareAndSet(false, true)) {
                int seen = this.clears;
                Thread.ofPlatform().name("hotwire-store-cache-sizes").daemon().start(() -> {
                    try {
                        Map<String, Long> out = new HashMap<>();
                        StoreScreens.this.findCache().findSizes().forEach((kind, bytes) -> out.put(
                                kind.name().toLowerCase(Locale.ROOT), bytes));
                        synchronized (this) {
                            if (this.clears == seen) {
                                this.sizes = out;
                                this.sizesAt = System.nanoTime();
                            }
                        }
                    } finally {
                        this.reading.set(false);
                    }
                });
            }
            return this.sizes;
        }

        @Override
        public void clear(@Nullable String kind) {
            StoreScreens.this.findCache().clear(kind == null ? null
                    : StoreCache.Kind.valueOf(kind.toUpperCase(Locale.ROOT)));

            synchronized (this) {
                this.clears++;
                Map<String, Long> left = new HashMap<>(this.sizes);
                left.keySet().removeIf(one -> kind == null || one.equals(kind));
                this.sizes = left;
                this.sizesAt = 0;
            }
        }

        @Override
        public int getLimit() {
            return CacheLimit.readStore();
        }

        @Override
        public void setLimit(int megabytes) {
            CacheLimit.writeStore(megabytes);
            StoreScreens.this.findCache().setLimitBytes((long) CacheLimit.readStore() << 20);
        }
    };

    private StoreCache findCache() {
        ModStore made = this.store;
        return made != null ? made.getModel().getCache() : new StoreCache(CacheLimit.findStoreFolder()
                .resolve("answers"), (long) CacheLimit.readStore() << 20);
    }

    @Nullable ModStore getStore() {
        return this.store;
    }

    @Nullable StorePage findShown() {
        ModScreen screen = this.engine.screen;
        return screen != null && Games.getNow().isHotwireShown() ? screen.findShownStore() : null;
    }

    void openStoreNow(String words, @Nullable Object back) {
        ModStore made = this.findStore();
        if (!words.isEmpty()) {
            made.getModel().setWords(words);
        }
        this.openStore(made, back);
    }

    void openVersionsNow(String projectId, String title, @Nullable Object back) {
        ModStore made = this.findStore();
        StoreModel model = made.getModel();
        if (model.getKind() != ModrinthClient.Kind.MOD) {
            model.setKind(ModrinthClient.Kind.MOD);
        }
        this.openStore(made, back);
        StorePage shown = this.findShown();
        if (shown != null) {
            shown.showVersions(projectId, title);
        }
    }

    void addFromStoreNow(String projectId, String versionId, @Nullable Object back) {
        ModStore made = this.store;
        if (made != null) {
            this.many.clear();
            this.addFromStore(made, back, projectId, versionId, projectId, false);
        }
    }

    void addManyFromStoreNow(List<String> projectIds, @Nullable Object back) {
        ModStore made = this.store;
        if (made != null) {
            this.addManyFromStore(made, back, projectIds, projectIds);
        }
    }

    private void addManyFromStore(ModStore made, @Nullable Object back, List<String> projectIds,
            List<String> titles) {
        this.many.clear();
        this.engine.showMessage(Lang.get("hotwire.store.downloading", Lang.get("hotwire.add.many",
                projectIds.size())), false);

        Map<Integer, ModFetch> all = new TreeMap<>();
        int[] left = {projectIds.size()};
        for (int at = 0; at < projectIds.size(); at++) {
            int place = at;
            String projectId = projectIds.get(at);
            Runnable answered = () -> {
                this.fetching.remove(projectId);
                if (--left[0] == 0) {
                    this.addModFetch(back, List.copyOf(all.values()));
                }
            };
            if (!this.fetching.add(projectId)) {
                left[0]--;
                continue;
            }
            made.fetch(projectId, "", titles.get(at), (jars, projects) -> {
                all.put(place, new ModFetch(jars, projects));
                answered.run();
            }, failure -> {
                this.engine.showMessage(failure, true);
                answered.run();
            });
        }
    }

    private record ModFetch(List<Path> jars, List<String> projects) {
    }

    private void addModFetch(@Nullable Object back, List<ModFetch> all) {
        if (!Games.getNow().isHotwireShown()) {
            Games.getNow().showScreen(this.engine.getScreens().makeScreen(back));
        }
        Set<Path> jars = new LinkedHashSet<>();
        for (ModFetch one : all) {
            this.jars.remember(one.jars(), one.projects());
            one.jars().stream().filter(jar -> !this.engine.isInstalledJar(jar)).forEach(jars::add);
            this.many.add(() -> this.jars.queue(one.jars(), false, one.projects(), true));
        }
        if (jars.size() < 2) {
            this.addNextOfMany();
        } else {
            this.engine.addTogether(List.copyOf(jars), this::addNextOfMany, this.many::clear);
        }
    }

    void addNextOfMany() {
        if (this.fetching.isEmpty() && !this.engine.getProgress().isBusy()) {
            Runnable next = this.many.poll();
            if (next != null) {
                next.run();
            }
        }
    }

    boolean hasMany() {
        return !this.many.isEmpty();
    }

    void dropMany() {
        this.many.clear();
    }

    void openStore(ModStore made, @Nullable Object back) {
        if (this.engine.screen == null || !Games.getNow().isHotwireShown()) {
            Games.getNow().showScreen(this.engine.getScreens().makeScreen(back));
        }
        Objects.requireNonNull(this.engine.screen).showStore(made.getModel(), new StorePage.Game() {
            @Override
            public void addFromStore(String projectId, String versionId, String title) {
                StoreScreens.this.many.clear();
                StoreScreens.this.addFromStore(made, back, projectId, versionId, title, false);
            }

            @Override
            public void addManyFromStore(List<ModrinthClient.Hit> hits) {
                StoreScreens.this.addManyFromStore(made, back, hits.stream().map(ModrinthClient.Hit::projectId)
                        .toList(), hits.stream().map(ModrinthClient.Hit::title).toList());
            }

            @Override
            public void queueFromStore(String projectId, String versionId, String title) {
                StoreScreens.this.queueFromStore(made, projectId, versionId, title);
            }

            @Override
            public void saveFromStore(String projectId, String versionId, String title) {
                StoreScreens.this.saveFromStore(made, projectId, versionId, title);
            }

            @Override
            public void openLink(String link) {
                Games.getNow().openLink(link);
            }
        }, made.getIcons(), made.getLoader(), made.getGameVersion());
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void queueFromStore(ModStore made, String projectId, String versionId, String title) {
        if (this.isShowingPacks(made)) {
            this.fetchPack(made, projectId, versionId, title);
            return;
        }
        if (!this.fetching.add(projectId)) {
            return;
        }
        made.fetch(projectId, versionId, title, (fetched, projects) -> {
            this.fetching.remove(projectId);

            this.engine.tasks.submit("queue " + projectId, () -> this.jars.prepareForNextStart(fetched),
                    staged -> this.jars.tellQueued(fetched, projects, staged, this.engine::getPendingChanges));
        }, failure -> {
            this.fetching.remove(projectId);
            this.engine.showMessage(failure, true);
        });
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    private void saveFromStore(ModStore made, String projectId, String versionId, String title) {
        if (!this.fetching.add(projectId)) {
            return;
        }
        made.fetch(projectId, versionId, title, (fetched, projects) -> {
            this.fetching.remove(projectId);
            Path folder = StoreApi.findDownloads();
            this.engine.tasks.submit("save " + projectId, () -> saveInto(folder, fetched), failure -> {
                if (failure.isEmpty()) {
                    this.engine.showMessage(Lang.get("hotwire.store.saved", title, folder), false);
                    Games.getNow().openFolder(folder);
                } else {
                    this.engine.showMessage(Lang.get("hotwire.store.download_failed", title, failure), true);
                }
            });
        }, failure -> {
            this.fetching.remove(projectId);
            this.engine.showMessage(failure, true);
        });
    }

    private static String saveInto(Path folder, List<Path> jars) {
        try {
            Files.createDirectories(folder);

            for (Path jar : jars) {
                Path named = folder.resolve(jar.getFileName());
                if (Files.exists(named) && Files.mismatch(named, jar) >= 0) {
                    named = StoreApi.findFree(named);
                }
                Files.copy(jar, named, StandardCopyOption.REPLACE_EXISTING);
            }
            return "";
        } catch (IOException e) {
            return e.toString();
        }
    }

    private boolean isShowingPacks(ModStore made) {
        return this.packs != null && made.getModel().isShowingPacks();
    }

    private void fetchPack(ModStore made, String projectId, String versionId, String title) {
        StoreModel.Packs packs = this.packs;
        if (packs != null) {
            packs.fetch(made.getModel().getKind(), projectId, versionId, title);
        }
    }

    private void addFromStore(ModStore made, @Nullable Object back, String projectId, String versionId,
            String title, boolean unasked) {
        this.engine.showMessage(Lang.get("hotwire.store.downloading", title), false);
        if (this.isShowingPacks(made)) {
            this.fetchPack(made, projectId, versionId, title);
            return;
        }
        if (!this.fetching.add(projectId)) {
            return;
        }
        StoreModel model = made.getModel();
        StoreModel.Card card = model.getCardsByProject().get(projectId);
        boolean update = model.isInstalledProject(projectId) || (card != null && card.installed());
        made.fetch(projectId, versionId, title, (fetched, projects) -> {
            this.fetching.remove(projectId);
            if (fetched.size() > 1) {
                this.engine.showMessage(Lang.get("hotwire.store.getting_with", title, fetched.size() - 1), false);
            }
            if (!Games.getNow().isHotwireShown()) {
                Games.getNow().showScreen(this.engine.getScreens().makeScreen(back));
            }
            List<ModManifest> manifests = fetched.stream().map(JarLookup::findManifest).filter(Objects::nonNull)
                    .toList();
            List<Path> fresh = fetched.stream().filter(jar -> !this.engine.isInstalledJar(jar)).toList();
            if (!update && manifests.size() == fetched.size() && fresh.size() > 1
                    && ModAdder.isStartedByOneOf(manifests)) {
                Path asked = fetched.getLast();
                this.jars.remember(fetched, projects);
                this.engine.addWith(asked, fresh.subList(0, fresh.size() - 1));
                this.jars.queue(List.of(asked), false, List.of(projects.getLast()), unasked);
                return;
            }
            this.jars.queue(fetched, update, projects, unasked);
        }, failure -> {
            this.fetching.remove(projectId);
            this.engine.showMessage(failure, true);

            this.addNextOfMany();
        });
    }
}
