package dev.moon.hotwire.modrinth;

import dev.moon.hotwire.concurrent.Tasks;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StoreModel implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(StoreModel.class);
    public static final int PAGE = 40;

    static final long TYPING_PAUSE_NANOS = 300_000_000L;
    private static final int MOST_ANSWERS = 24;

    public record Card(ModrinthClient.Hit hit, boolean installed, ModrinthClient.@Nullable Version update) {
    }

    public enum PackState { MISSING, DOWNLOADING, OFF, ON, NEEDS_WORLD }

    public record PackEnd(boolean ok, String said) {
    }

    public interface Packs {
        Packs NONE = new Packs() {
            @Override
            public PackState find(ModrinthClient.Kind kind, String projectId) {
                return PackState.MISSING;
            }

            @Override
            public CompletableFuture<PackEnd> toggle(ModrinthClient.Kind kind, String projectId) {
                return CompletableFuture.completedFuture(new PackEnd(false, ""));
            }

            @Override
            public void fetch(ModrinthClient.Kind kind, String projectId, String versionId, String title) {
            }
        };

        PackState find(ModrinthClient.Kind kind, String projectId);

        void fetch(ModrinthClient.Kind kind, String projectId, String versionId, String title);

        CompletableFuture<PackEnd> toggle(ModrinthClient.Kind kind, String projectId);

        default List<Card> listLocal(ModrinthClient.Kind kind, boolean updates) {
            return List.of();
        }

        default void update(ModrinthClient.Kind kind, String name, ModrinthClient.Version version, Runnable done) {
        }

        default void move(ModrinthClient.Kind kind, String name, String other) {
        }

        default void applyOrder(ModrinthClient.Kind kind) {
        }

        default byte @Nullable [] readIcon(String icon) {
            return null;
        }

        default @Nullable CompletableFuture<PackEnd> addFile(ModrinthClient.@Nullable Kind kind, Path file) {
            return null;
        }
    }

    public static final String FILE = "file:";

    public static final String LOCAL_ICON = "local:";

    private record Answer(List<Card> cards, int total) {
    }

    private final ModrinthClient client;
    private final Downloads downloads = new Downloads();
    private final StoreCache cache;
    private final Predicate<String> isInstalled;
    private final Runnable onChanged;
    private final ExecutorService worker = Tasks.makeQuiet("hotwire-store-", 1);
    private final AtomicInteger asked = new AtomicInteger();

    private final Map<String, Answer> answers = new LinkedHashMap<>(MOST_ANSWERS, 0.75f, true);

    private volatile String words = "";
    private volatile String category = "";
    private volatile Consumer<List<String>> saveHidden = hidden -> { };
    private volatile boolean hideInstalled;
    private List<Card> shown = List.of();
    private @Nullable List<Card> shownFrom;
    private boolean shownHiding;
    private volatile ModrinthClient.Kind kind = ModrinthClient.Kind.MOD;
    private volatile Packs packs = Packs.NONE;

    private volatile boolean local;
    private volatile Consumer<Boolean> saveLocal = local -> { };
    private volatile BooleanSupplier updateChecks = () -> true;
    private volatile List<Card> cards = List.of();
    private volatile int total;
    private volatile boolean loading;
    private volatile @Nullable String failure;
    private volatile long typedAt;
    private volatile boolean searchPending;

    private volatile int page;

    private volatile Set<String> installedProjects = Set.of();

    private volatile Set<String> installedHashes = Set.of();

    private volatile Map<String, String> queuedJars = Map.of();
    private volatile Map<String, ModrinthClient.Version> updates = Map.of();

    public StoreModel(ModrinthClient client, StoreCache cache, Predicate<String> isInstalled, Runnable onChanged) {
        this.client = client;
        this.cache = cache;
        this.isInstalled = isInstalled;
        this.onChanged = onChanged;
        this.worker.execute(cache::trim);
    }

    @SuppressWarnings("ReferenceEquality")
    public synchronized List<Card> getCards() {
        List<Card> all = this.cards;
        boolean hide = this.hideInstalled;
        if (all != this.shownFrom || hide != this.shownHiding) {
            this.shown = hide ? all.stream().filter(card -> !card.installed()).toList() : all;
            this.shownFrom = all;
            this.shownHiding = hide;
        }
        return this.shown;
    }

    public boolean isHidingInstalled() {
        return this.hideInstalled;
    }

    public void setHideInstalled(boolean hide) {
        this.hideInstalled = hide;
        this.client.setLeftOut(hide ? this.installedProjects : Set.of());
        this.searchFresh();
    }

    public int getTotal() {
        return this.total;
    }

    public boolean isSearching() {
        return this.searchPending || this.loading;
    }

    public boolean isLoading() {
        return this.loading;
    }

    public @Nullable String getFailure() {
        return this.failure;
    }

    public String getWords() {
        return this.words;
    }

    public String getCategory() {
        return this.category;
    }

    public void setWords(String words) {
        this.words = words;
        this.typedAt = System.nanoTime();
        this.searchPending = true;
    }

    public void setCategory(String category) {
        this.category = category;
        this.searchFresh();
    }

    public ModrinthClient.Kind getKind() {
        return this.kind;
    }

    public Packs getPacks() {
        return this.packs;
    }

    public void setPacks(Packs packs) {
        this.packs = packs;
    }

    public boolean isShowingPacks() {
        return this.kind != ModrinthClient.Kind.MOD;
    }

    public void useLocal(boolean local, Consumer<Boolean> save, BooleanSupplier updates) {
        this.local = local;
        this.saveLocal = save;
        this.updateChecks = updates;
    }

    public boolean canShowLocal() {
        return this.kind == ModrinthClient.Kind.RESOURCE_PACK || this.kind == ModrinthClient.Kind.SHADER;
    }

    public boolean isLocal() {
        return this.local && this.canShowLocal();
    }

    public void setLocal(boolean local) {
        this.local = local;
        this.saveLocal.accept(local);
        this.searchFresh();
    }

    public void relist() {
        if (this.isLocal()) {
            this.searchFresh();
        }
    }

    public void updatePack(String projectId, ModrinthClient.Version version) {
        if (projectId.startsWith(FILE)) {
            this.packs.update(this.kind, projectId.substring(FILE.length()), version, this::relist);
        }
    }

    private void listLocal() {
        int ticket = this.asked.incrementAndGet();
        ModrinthClient.Kind kind = this.kind;
        String words = this.words.strip().toLowerCase(Locale.ROOT);
        boolean updates = this.updateChecks.getAsBoolean();
        this.cards = List.of();
        this.total = 0;
        this.loading = true;

        this.worker.execute(() -> {
            this.showLocal(ticket, kind, words, false);
            if (updates) {
                this.showLocal(ticket, kind, words, true);
            }
        });
    }

    private void showLocal(int ticket, ModrinthClient.Kind kind, String words, boolean updates) {
        List<Card> found;
        try {
            found = this.packs.listLocal(kind, updates).stream()
                    .filter(card -> card.hit().title().toLowerCase(Locale.ROOT).contains(words)).toList();
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] the store could not list the {} folder: {}", kind, e.toString());

            if (updates) {
                return;
            }
            found = List.of();
        }
        if (ticket == this.asked.get()) {
            this.cards = found;
            this.total = found.size();
            this.loading = false;
            this.onChanged.run();
        }
    }

    public PackState findPackState(String projectId) {
        return this.packs.find(this.kind, projectId);
    }

    public boolean movePackTo(String projectId, String otherId) {
        List<Card> now = new ArrayList<>(this.cards);
        int from = findCard(now, projectId);
        int to = findCard(now, otherId);
        if (this.kind != ModrinthClient.Kind.RESOURCE_PACK || !this.isLocal() || from < 0 || to < 0 || from == to
                || !projectId.startsWith(FILE) || !otherId.startsWith(FILE)) {
            return false;
        }
        now.add(to, now.remove(from));
        this.cards = List.copyOf(now);
        this.packs.move(this.kind, projectId.substring(FILE.length()), otherId.substring(FILE.length()));
        this.onChanged.run();
        return true;
    }

    public void movePack(String projectId, int by) {
        int to = findCard(this.cards, projectId) + by;
        if (to >= 0 && to < this.cards.size() && this.movePackTo(projectId, this.cards.get(to).hit().projectId())) {
            this.applyPackOrder();
        }
    }

    public void applyPackOrder() {
        this.packs.applyOrder(this.kind);
    }

    private static int findCard(List<Card> cards, String projectId) {
        for (int at = 0; at < cards.size(); at++) {
            if (cards.get(at).hit().projectId().equals(projectId)) {
                return at;
            }
        }
        return -1;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public void togglePack(String projectId) {
        this.packs.toggle(this.kind, projectId);
    }

    public void setKind(ModrinthClient.Kind kind) {
        this.kind = kind;
        this.category = "";
        this.searchFresh();
    }

    public void open() {
        if (this.cards.isEmpty() && !this.loading) {
            this.searchFresh();
        }
    }

    private volatile boolean grid;

    public boolean isGrid() {
        return this.grid;
    }

    public void setGrid(boolean grid) {
        this.grid = grid;
    }

    public void tick() {
        if (this.searchPending && System.nanoTime() - this.typedAt >= TYPING_PAUSE_NANOS) {
            this.searchPending = false;
            this.searchFresh();
        }
    }

    public int getPage() {
        return this.page;
    }

    public int countPages() {
        return (this.total + PAGE - 1) / PAGE;
    }

    public void showPage(int page) {
        if (page == this.page || page < 0 || page >= this.countPages()) {
            return;
        }
        this.page = page;
        this.failure = null;
        Answer answered;
        synchronized (this.answers) {
            answered = this.answers.get(this.findKey(this.kind, this.words, this.category));
        }
        if (answered != null) {
            this.asked.incrementAndGet();
            this.cards = answered.cards();
            this.loading = false;
            this.onChanged.run();
            return;
        }
        this.cards = List.of();
        this.ask(page * PAGE, List.of());
    }

    public void showMore() {
        if (this.isLocal() || this.loading || this.failure != null || this.page + 1 >= this.countPages()) {
            return;
        }

        int next = this.page + 1;
        this.page = next;
        this.ask(next * PAGE, this.cards);
    }

    public void retryMore() {
        this.failure = null;
        this.showMore();
    }

    private void searchFresh() {
        this.failure = null;
        this.page = 0;
        if (this.isLocal()) {
            this.listLocal();
            return;
        }
        Answer answered;
        synchronized (this.answers) {
            answered = this.answers.get(this.findKey(this.kind, this.words, this.category));
        }
        if (answered != null) {
            this.asked.incrementAndGet();
            this.cards = answered.cards();
            this.total = answered.total();
            this.loading = false;
            this.onChanged.run();
            return;
        }
        if (this.showSaved()) {
            return;
        }
        this.cards = List.of();
        this.total = 0;
        this.ask(0, List.of());
    }

    private void show(ModrinthClient.Search found, ModrinthClient.Kind kind, String words, String category,
            List<Card> before) {
        List<Card> next = new ArrayList<>(before);
        for (ModrinthClient.Hit hit : found.hits()) {
            next.add(this.makeCard(hit));
        }
        this.cards = Collections.unmodifiableList(next);
        this.total = found.total();

        if (before.isEmpty()) {
            this.saveAnswer(kind, words, category, this.cards, this.total);
        }
        this.loading = false;
    }

    private boolean showSaved() {
        ModrinthClient.Kind kind = this.kind;
        String words = this.words;
        String category = this.category;
        String key = this.findPageKey(kind, words, category, 0);
        StoreCache.Entry saved = this.cache.findTextEntry(StoreCache.Kind.SEARCH, key).orElse(null);
        ModrinthClient.Search found = saved == null ? null : this.readCached(saved.text());
        if (saved == null || found == null) {
            return false;
        }
        int ticket = this.asked.incrementAndGet();
        this.show(found, kind, words, category, List.of());
        this.onChanged.run();
        if (!saved.fresh()) {
            this.worker.execute(() -> this.refresh(ticket, kind, words, category, 0, key, List.of()));
        }
        return true;
    }

    private String findKey(ModrinthClient.Kind kind, String words, String category) {
        return this.client.getScope() + ":" + kind + ":" + words + ":" + category + ":" + this.page
                + this.findHiddenKey();
    }

    private String findPageKey(ModrinthClient.Kind kind, String words, String category, int offset) {
        return this.client.getScope() + ":" + kind.getProjectType() + ":" + words + ":" + category + ":" + offset
                + ":" + PAGE + this.findHiddenKey();
    }

    private String findHiddenKey() {
        List<String> hidden = this.client.getHiddenCategories();
        List<String> out = this.client.getLeftOut();
        return (hidden.isEmpty() ? "" : ":-" + String.join(",", hidden))
                + (out.isEmpty() ? "" : ":x" + Integer.toHexString(out.hashCode()));
    }

    public void useHiddenCategories(List<String> hidden, Consumer<List<String>> save) {
        this.client.setHiddenCategories(hidden);
        this.saveHidden = save;
    }

    public List<String> getHiddenCategories() {
        return this.client.getHiddenCategories();
    }

    public void toggleHidden(String category) {
        List<String> hidden = new ArrayList<>(this.client.getHiddenCategories());
        if (!hidden.remove(category)) {
            hidden.add(category);
        }
        this.client.setHiddenCategories(hidden);
        this.saveHidden.accept(this.client.getHiddenCategories());
        this.category = Stream.of(this.category.split(",", -1))
                .filter(tag -> !this.client.getHiddenCategories().contains(tag)).collect(Collectors.joining(","));
        this.searchFresh();
    }

    public void setBrowsing(String loader, String gameVersion) {
        this.client.setBrowsing(loader, gameVersion);
        this.searchFresh();
    }

    public void setFilters(ModrinthClient.Order order, ModrinthClient.Side side) {
        this.client.setOrder(order);
        this.client.setSide(side);
        this.searchFresh();
    }

    public boolean canAdd() {
        return this.client.isBrowsingOwn();
    }

    public void findGameVersions(Consumer<List<String>> then) {
        this.worker.execute(() -> {
            List<String> versions;
            try {
                versions = this.client.findGameVersions();
            } catch (IOException | RuntimeException e) {
                versions = List.of(this.client.getGameVersion());
            }
            then.accept(versions);
        });
    }

    private void saveAnswer(ModrinthClient.Kind kind, String words, String category, List<Card> cards, int total) {
        synchronized (this.answers) {
            this.answers.put(this.findKey(kind, words, category), new Answer(cards, total));
            if (this.answers.size() > MOST_ANSWERS) {
                this.answers.remove(this.answers.keySet().iterator().next());
            }
        }
    }

    private void clearAnswers() {
        synchronized (this.answers) {
            this.answers.clear();
        }
    }

    private void ask(int offset, List<Card> before) {
        int ticket = this.asked.incrementAndGet();
        String words = this.words;
        String category = this.category;
        ModrinthClient.Kind kind = this.kind;
        this.loading = true;
        this.onChanged.run();
        this.worker.execute(() -> {
            String key = this.findPageKey(kind, words, category, offset);
            ModrinthClient.Search found;
            boolean stale;
            try {
                StoreCache.Entry saved = this.cache.findTextEntry(StoreCache.Kind.SEARCH, key).orElse(null);
                found = saved == null ? null : this.readCached(saved.text());
                stale = saved != null && found != null && !saved.fresh();
                if (found == null) {
                    found = this.client.search(kind, words, category, offset, PAGE);
                    this.cache.saveText(StoreCache.Kind.SEARCH, key, SearchJson.write(found));
                }
            } catch (IOException | RuntimeException e) {
                if (ticket == this.asked.get()) {
                    if (!before.isEmpty()) {
                        this.page = offset / PAGE - 1;
                    }
                    this.failure = e.getMessage() == null ? e.toString() : e.getMessage();
                    this.loading = false;
                    this.onChanged.run();
                }
                LOGGER.info("[Hotwire] the store's search failed: {}", e.toString());
                return;
            }
            if (ticket != this.asked.get()) {
                return;
            }
            this.show(found, kind, words, category, before);
            this.onChanged.run();
            if (stale) {
                this.refresh(ticket, kind, words, category, offset, key, before);
            }
        });
    }

    private void refresh(int ticket, ModrinthClient.Kind kind, String words, String category, int offset,
            String key, List<Card> before) {
        ModrinthClient.Search fresh;
        try {
            fresh = this.client.search(kind, words, category, offset, PAGE);
        } catch (IOException | RuntimeException e) {
            LOGGER.info("[Hotwire] the store's search could not be asked again: {}", e.toString());
            return;
        }
        this.cache.saveText(StoreCache.Kind.SEARCH, key, SearchJson.write(fresh));
        if (ticket != this.asked.get()) {
            return;
        }
        List<Card> next = new ArrayList<>(before);
        for (ModrinthClient.Hit hit : fresh.hits()) {
            next.add(this.makeCard(hit));
        }
        this.cards = Collections.unmodifiableList(next);
        this.total = fresh.total();
        if (before.isEmpty()) {
            this.saveAnswer(kind, words, category, this.cards, this.total);
        }
        this.onChanged.run();
    }

    private Card makeCard(ModrinthClient.Hit hit) {
        boolean installed = this.installedProjects.contains(hit.projectId()) || this.isInstalled.test(hit.slug())
                || this.isInstalled.test(hit.projectId());
        return new Card(hit, installed, this.updates.get(hit.projectId()));
    }

    public void setInstalled(Set<String> projects, Map<String, ModrinthClient.Version> updates) {
        this.installedProjects = Set.copyOf(projects);
        this.updates = Map.copyOf(updates);
        List<Card> next = new ArrayList<>();
        for (Card card : this.cards) {
            next.add(this.makeCard(card.hit()));
        }
        this.cards = Collections.unmodifiableList(next);
        this.clearAnswers();
        this.onChanged.run();
    }

    public void setInstalledHashes(Set<String> hashes) {
        this.installedHashes = Set.copyOf(hashes);
    }

    public boolean isInstalledVersion(ModrinthClient.Version version) {
        return this.installedHashes.contains(version.sha512().toLowerCase(Locale.ROOT));
    }

    public Map<String, ModrinthClient.Version> getUpdates() {
        return this.updates;
    }

    public boolean isInstalledProject(String projectId) {
        return this.installedProjects.contains(projectId) || this.isInstalled.test(projectId);
    }

    public void findProject(ModrinthClient.Hit hit, Consumer<ModrinthClient.Project> then, Consumer<String> failed) {
        this.worker.execute(() -> {
            String key = hit.projectId() + ":" + hit.modified();
            try {
                ModrinthClient.Project found = hit.modified().isEmpty() ? null : this.cache.findText(
                        StoreCache.Kind.PAGE, key).map(this::readCachedProject).orElse(null);
                if (found == null) {
                    found = this.client.findProject(hit.projectId());
                    this.cache.saveText(StoreCache.Kind.PAGE, key, SearchJson.writeProject(found));
                }
                then.accept(found);
            } catch (IOException | RuntimeException e) {
                failed.accept(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        });
    }

    private ModrinthClient.@Nullable Project readCachedProject(String json) {
        try {
            return SearchJson.readProject(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ModrinthClient.@Nullable Search readCached(String json) {
        try {
            return SearchJson.read(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public void run(Runnable work) {
        this.worker.execute(work);
    }

    public void findVersions(ModrinthClient.Hit hit, Consumer<List<ModrinthClient.Version>> then,
            Consumer<String> failed) {
        ModrinthClient.Kind asked = this.kind;
        this.worker.execute(() -> {
            String key = this.client.getScope() + ":" + asked.getProjectType() + ":" + hit.projectId() + ":"
                    + hit.modified();
            try {
                List<ModrinthClient.Version> found = hit.modified().isEmpty() ? null : this.cache.findText(
                        StoreCache.Kind.VERSIONS, key).map(this::readCachedVersions).orElse(null);
                if (found == null) {
                    found = this.client.findVersions(asked, hit.projectId());
                    this.cache.saveText(StoreCache.Kind.VERSIONS, key, SearchJson.writeVersions(found));
                }
                then.accept(found);
            } catch (IOException | RuntimeException e) {
                failed.accept(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        });
    }

    private @Nullable List<ModrinthClient.Version> readCachedVersions(String json) {
        try {
            return SearchJson.readVersions(json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public ModrinthClient getClient() {
        return this.client;
    }

    public Downloads getDownloads() {
        return this.downloads;
    }

    public StoreCache getCache() {
        return this.cache;
    }

    @Override
    public void close() {
        this.worker.shutdownNow();
    }

    @SuppressWarnings("ReferenceEquality")
    public Map<String, Card> getCardsByProject() {
        List<Card> now = this.cards;
        ByProject known = this.byProject;
        if (known.of() != now) {
            Map<String, Card> out = new HashMap<>();
            now.forEach(card -> out.put(card.hit().projectId(), card));
            known = new ByProject(now, Collections.unmodifiableMap(out));
            this.byProject = known;
        }
        return known.cards();
    }

    private record ByProject(List<Card> of, Map<String, Card> cards) {
    }

    private volatile ByProject byProject = new ByProject(List.of(), Map.of());

    public boolean isQueuedProject(String projectId) {
        return this.queuedJars.containsKey(projectId);
    }

    public void markQueued(String projectId, String jar) {
        Map<String, String> more = new HashMap<>(this.queuedJars);
        more.put(projectId, jar);
        this.queuedJars = Map.copyOf(more);
    }

    public void dropUnqueued(Set<String> jars) {
        Map<String, String> still = new HashMap<>(this.queuedJars);
        still.values().retainAll(jars);
        this.queuedJars = Map.copyOf(still);
    }

    public void markRemoved(String projectId) {
        Set<String> fewer = new HashSet<>(this.installedProjects);
        if (!fewer.remove(projectId)) {
            return;
        }
        this.setInstalled(fewer, this.updates);
    }

    public void markInstalled(String projectId) {
        Set<String> more = new HashSet<>(this.installedProjects);
        more.add(projectId);
        this.installedProjects = Set.copyOf(more);
        Map<String, ModrinthClient.Version> fewer = new HashMap<>(this.updates);
        fewer.remove(projectId);
        this.updates = Map.copyOf(fewer);
        List<Card> next = new ArrayList<>();
        for (Card card : this.cards) {
            next.add(card.hit().projectId().equals(projectId) ? new Card(card.hit(), true, null) : card);
        }
        this.cards = Collections.unmodifiableList(next);
        this.clearAnswers();
        this.onChanged.run();
    }
}
