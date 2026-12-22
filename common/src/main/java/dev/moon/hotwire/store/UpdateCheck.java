package dev.moon.hotwire.store;

import dev.moon.hotwire.engine.CacheLimit;
import dev.moon.hotwire.engine.InstalledMods;
import dev.moon.hotwire.engine.LoadedMods;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.modrinth.Channel;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.UpdateFrom;
import dev.moon.hotwire.modrinth.UpdateMemory;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.update.UpdateOffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class UpdateCheck {
    private static final Logger LOGGER = LoggerFactory.getLogger(UpdateCheck.class);

    private static volatile Supplier<List<String>> ignoredUpdates = List::of;

    private final InstalledMods installed;
    private final ModrinthClient client = LoadedMods.makeStoreClient();
    private final Path folder = FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("store");

    private volatile Set<String> installedProjects = Set.of();
    private volatile Map<String, String> idByProject = Map.of();

    private volatile Set<String> installedHashes = Set.of();

    private volatile Downloads downloads = new Downloads();

    private Path findMemoryFile() {
        return CacheLimit.findStoreFolder().resolve("updates-" + this.client.getScope().replaceAll("[^A-Za-z0-9.-]",
                "_") + "-" + String.join("+", Channel.findAllowed()) + ".gz");
    }
    private static final long RECENT_NANOS = 60_000_000_000L;
    private final AtomicInteger newlyFound = new AtomicInteger();

    private final Queue<String> installedSince = new ConcurrentLinkedQueue<>();

    private final List<Consumer<List<UpdateOffer>>> asking = new ArrayList<>();
    private boolean checking;
    private volatile @Nullable OfferMatch lastFound;

    private volatile Map<String, String> projectById = Map.of();
    private volatile Map<String, Path> namedJars = Map.of();
    private volatile Set<String> namedHashes = Set.of();
    private volatile long nameAgainAt;
    private final AtomicBoolean naming = new AtomicBoolean();

    private record OfferMatch(Map<String, Path> jars, long atNanos, List<UpdateOffer> offers, String asked) {
    }

    private static String describeAsked() {
        return Channel.findAllowed() + " " + ignoredUpdates.get();
    }

    public UpdateCheck(InstalledMods installed) {
        this.installed = installed;
    }

    @SuppressWarnings("ThreadPriorityCheck")
    public void start(Consumer<List<UpdateOffer>> then) {
        synchronized (this.asking) {
            if (this.checking) {
                this.asking.add(then);
                return;
            }
            this.checking = true;
        }
        Thread.ofPlatform().name("hotwire-updates").daemon().priority(Thread.MIN_PRIORITY).start(() -> {
            List<Consumer<List<UpdateOffer>>> askers = List.of(then);
            while (!askers.isEmpty()) {
                List<UpdateOffer> offers = new ArrayList<>();
                try {
                    offers.addAll(this.find());
                } catch (IOException | RuntimeException e) {
                    LOGGER.info("[Hotwire] the update check could not ask Modrinth: {}", e.toString());
                }
                for (Consumer<List<UpdateOffer>> asker : askers) {
                    try {
                        asker.accept(offers);
                    } catch (RuntimeException e) {
                        LOGGER.warn("[Hotwire] the update check's answer was not taken", e);
                    }
                }
                synchronized (this.asking) {
                    askers = List.copyOf(this.asking);
                    this.asking.clear();
                    this.checking = !askers.isEmpty();
                }
            }
        });
    }

    public void noteInstalled(String projectId) {
        this.installedSince.add(projectId);
    }

    public Map<String, String> findProjectById() {
        Map<String, Path> jars = this.installed.getJarsByTopLevel();
        if (!jars.equals(this.namedJars) && System.nanoTime() >= this.nameAgainAt
                && this.naming.compareAndSet(false, true)) {
            Thread.ofPlatform().name("hotwire-naming").daemon().start(() -> {
                try {
                    this.nameJars(jars);
                } finally {
                    this.naming.set(false);
                }
            });
        }
        return this.projectById;
    }

    private void nameJars(Map<String, Path> jars) {
        Map<String, Path> files = new LinkedHashMap<>();
        Map<String, String> idByName = nameEach(jars, files);
        Map<String, String> hashByName = FileHashes.findSha512ByName(files);
        this.namedHashes = hashByName.values().stream().map(hash -> hash.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        UpdateMemory memory = UpdateMemory.read(this.findMemoryFile());
        Map<String, String> named = new HashMap<>();
        Map<String, String> unheard = new HashMap<>();
        hashByName.forEach((name, hash) -> {
            UpdateMemory.Entry entry = memory.find(hash);
            if (entry == null) {
                unheard.put(name, hash);
            } else if (!entry.isUnknown()) {
                named.put(idByName.getOrDefault(name, name), entry.projectId());
            }
        });
        boolean answered = true;
        if (!unheard.isEmpty()) {
            try {
                this.client.findByHashes(unheard).forEach((name, version) ->
                        named.put(idByName.getOrDefault(name, name), version.projectId()));
            } catch (IOException | RuntimeException e) {
                answered = false;
                LOGGER.info("[Hotwire] {} jars were not named by Modrinth: {}", unheard.size(), e.toString());
            }
        }
        this.projectById = Map.copyOf(named);
        if (answered) {
            this.namedJars = jars;
        } else {
            this.nameAgainAt = System.nanoTime() + 60_000_000_000L;
        }
    }

    public void nameInstalledNow() {
        if (this.naming.compareAndSet(false, true)) {
            try {
                this.nameJars(this.installed.getJarsByTopLevel());
            } finally {
                this.naming.set(false);
            }
        }
    }

    public Set<String> getNamedProjects() {
        return Set.copyOf(this.projectById.values());
    }

    public Set<String> getNamedHashes() {
        return this.namedHashes;
    }

    public long findWaitSeconds() {
        return this.client.findWaitSeconds();
    }

    public List<UpdateOffer> findNow() throws IOException {
        return this.find();
    }

    public List<UpdateOffer> findRecent() throws IOException {
        OfferMatch last = this.lastFound;
        if (last != null && System.nanoTime() - last.atNanos() < RECENT_NANOS
                && last.jars().equals(this.installed.getJarsByTopLevel()) && last.asked().equals(describeAsked())) {
            return last.offers();
        }
        return this.find();
    }

    private static Map<String, String> nameEach(Map<String, Path> jars, Map<String, Path> files) {
        Map<String, String> idByName = new HashMap<>();
        jars.forEach((id, jar) -> {
            String name = String.valueOf(jar.getFileName());
            String own = files.containsKey(name) ? jar.toString() : name;
            files.put(own, jar);
            idByName.put(own, id);
        });
        return idByName;
    }

    private List<UpdateOffer> find() throws IOException {
        Map<String, Path> jars = this.installed.getJarsByTopLevel();
        Map<String, Path> files = new LinkedHashMap<>();
        Map<String, String> idByName = nameEach(jars, files);
        Map<String, String> hashByName = FileHashes.findSha512ByName(files);
        if (hashByName.isEmpty()) {
            return List.of();
        }
        UpdateMemory memory = UpdateMemory.read(this.findMemoryFile());

        List<String> installedSince = new ArrayList<>();
        for (String project = this.installedSince.poll(); project != null; project = this.installedSince.poll()) {
            installedSince.add(project);
        }
        long now = System.currentTimeMillis();
        installedSince.forEach(project -> memory.markCurrent(project, now));
        memory.retain(hashByName.values());
        Map<String, ModrinthClient.Version> newest = this.recall(memory, hashByName, idByName);
        Set<String> known = new HashSet<>();
        Map<String, String> ids = new HashMap<>();
        newest.forEach((name, version) -> {
            known.add(version.projectId());
            ids.put(version.projectId(), idByName.getOrDefault(name, name));
        });
        hashByName.forEach((name, hash) -> {
            UpdateMemory.Entry entry = memory.find(hash);
            if (entry != null && !entry.isUnknown()) {
                known.add(entry.projectId());
                ids.putIfAbsent(entry.projectId(), idByName.getOrDefault(name, name));
            }
        });
        this.installedProjects = known;
        this.idByProject = ids;
        this.installedHashes = hashByName.values().stream().map(hash -> hash.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
        List<UpdateOffer> found = this.holdNamed(this.makeOffers(newest, hashByName, idByName, memory), hashByName);

        memory.retainTold(found.stream().map(UpdateOffer::versionId).toList());
        int fresh = 0;
        for (UpdateOffer offer : found) {
            fresh += memory.tell(offer.versionId()) ? 1 : 0;
        }
        this.newlyFound.addAndGet(fresh);
        memory.write();
        this.lastFound = new OfferMatch(Map.copyOf(jars), System.nanoTime(), List.copyOf(found), describeAsked());
        return found;
    }

    private Map<String, ModrinthClient.Version> recall(UpdateMemory memory, Map<String, String> hashByName,
            Map<String, String> idByName) throws IOException {
        Set<String> projects = memory.findProjects();
        Map<String, String> stamps = projects.isEmpty() ? Map.of() : this.client.findChanges(projects);
        Map<String, String> ask = memory.findToAsk(hashByName, stamps, Instant.now());
        if (!ask.isEmpty()) {
            Map<String, ModrinthClient.Version> answered = new HashMap<>(this.client.findNewest(ask,
                    Channel.findAllowed()));
            this.preventGoingBack(answered, ask);
            this.askByName(answered, ask, idByName);

            Map<String, String> unanswered = new HashMap<>(ask);
            unanswered.keySet().removeAll(answered.keySet());
            Map<String, ModrinthClient.Version> own = unanswered.isEmpty() ? Map.of()
                    : this.client.findByHashes(unanswered);
            Set<String> unstamped = new HashSet<>();
            own.values().forEach(version -> {
                if (!stamps.containsKey(version.projectId())) {
                    unstamped.add(version.projectId());
                }
            });
            answered.values().forEach(version -> {
                if (!stamps.containsKey(version.projectId())) {
                    unstamped.add(version.projectId());
                }
            });
            Map<String, String> more = unstamped.isEmpty() ? Map.of() : this.client.findChanges(unstamped);
            long now = System.currentTimeMillis();
            ask.forEach((name, hash) -> {
                ModrinthClient.Version version = answered.get(name);
                if (version == null) {
                    ModrinthClient.Version mine = own.get(name);
                    String project = mine == null ? "" : mine.projectId();
                    memory.put(hash, new UpdateMemory.Entry(project, stamps.getOrDefault(project,
                            more.getOrDefault(project, "")), null, now));
                    return;
                }
                String project = version.projectId();
                boolean same = version.sha512().equalsIgnoreCase(hash) || version.url().isEmpty();
                memory.put(hash, new UpdateMemory.Entry(project, stamps.getOrDefault(project,
                        more.getOrDefault(project, "")), same ? null : UpdateMemory.Newer.of(version), now));
            });
            LOGGER.info("[Hotwire] the update check asked Modrinth about {} of {} jars; the rest were as last time",
                    ask.size(), hashByName.size());
        }
        Map<String, ModrinthClient.Version> newest = new LinkedHashMap<>();
        hashByName.forEach((name, hash) -> {
            UpdateMemory.Entry entry = memory.find(hash);
            UpdateMemory.Newer newer = entry == null ? null : entry.newer();
            if (entry != null && newer != null) {
                newest.put(name, newer.toVersion(entry.projectId()));
            }
        });
        return newest;
    }

    private static final Pattern COPY_MARK = Pattern.compile("\\s*\\(\\d+\\)\\.jar$");

    private void askByName(Map<String, ModrinthClient.Version> answered, Map<String, String> ask,
            Map<String, String> idByName) {
        ModrinthClient own = this.client.asOwn();
        ask.forEach((name, hash) -> {
            String id = idByName.get(name);
            if (answered.containsKey(name) || id == null) {
                return;
            }
            try {
                ModrinthClient.Version newer = findNewerByFile(own.findVersions(ModrinthClient.Kind.MOD, id), name,
                        Channel::allows);
                if (newer != null) {
                    answered.put(name, newer);
                    LOGGER.info("[Hotwire] Modrinth does not know {}'s bytes; its project {} has the file by name,"
                            + " and {} is newer", name, id, newer.number());
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("[Hotwire] no project named {} answers for {}: {}", id, name, e.toString());
            }
        });
    }

    static ModrinthClient.@Nullable Version findNewerByFile(List<ModrinthClient.Version> newestFirst, String jarName,
            Predicate<ModrinthClient.Version> allowed) {
        String wanted = cleanFileName(jarName);
        ModrinthClient.Version mine = newestFirst.stream()
                .filter(version -> cleanFileName(version.fileName()).equals(wanted)).findFirst().orElse(null);
        if (mine == null) {
            return null;
        }
        for (ModrinthClient.Version version : newestFirst) {
            if (allowed.test(version) && version.published().compareTo(mine.published()) > 0) {
                return version;
            }
        }
        return null;
    }

    static String cleanFileName(String name) {
        String file = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        return COPY_MARK.matcher(file).replaceFirst(".jar").toLowerCase(Locale.ROOT);
    }

    public int takeNewlyFound() {
        return this.newlyFound.getAndSet(0);
    }

    public Set<String> getInstalledProjects() {
        return this.installedProjects;
    }

    public Set<String> getInstalledHashes() {
        return this.installedHashes;
    }

    public Map<String, String> getIdByProject() {
        return this.idByProject;
    }

    private void preventGoingBack(Map<String, ModrinthClient.Version> answered, Map<String, String> ask)
            throws IOException {
        if (answered.isEmpty() || Channel.findAllowed().contains("alpha")) {
            return;
        }
        Map<String, ModrinthClient.Version> running = this.client.findByHashes(ask);
        running.forEach((name, own) -> {
            ModrinthClient.Version offered = answered.get(name);
            if (offered != null && !own.published().isEmpty() && !offered.published().isEmpty()
                    && offered.published().compareTo(own.published()) < 0) {
                LOGGER.info("[Hotwire] {} {} is newer than {}, the newest the channel allows; no update offered",
                        name, own.number(), offered.number());
                answered.put(name, own);
            }
        });
    }

    private static boolean isIgnored(ModrinthClient.Version version) {
        List<String> ignored = ignoredUpdates.get();
        return ignored.contains(version.projectId()) || ignored.contains(version.projectId() + "@" + version.id());
    }

    public static void setIgnored(Supplier<List<String>> ignored) {
        ignoredUpdates = ignored;
    }

    private List<UpdateOffer> holdNamed(List<UpdateOffer> offers, Map<String, String> hashByName) {
        if (offers.isEmpty()) {
            return offers;
        }
        try {
            Map<String, UpdateOffer> byProject = new HashMap<>();
            offers.forEach(offer -> byProject.put(offer.projectId(), offer));
            return NamedVersions.hold(offers, this.client.findByHashes(hashByName).values(), id -> {
                try {
                    return this.client.findVersion(id);
                } catch (IOException e) {
                    LOGGER.info("[Hotwire] version {} could not be asked for: {}", id, e.toString());
                    return null;
                }
            }, project -> {
                UpdateOffer own = byProject.get(project);
                String id = this.idByProject.get(project);
                return own != null ? own.name() : this.installed.find(id == null ? project : id)
                        .map(ModManifest::name).orElse(project);
            });
        } catch (IOException e) {
            LOGGER.info("[Hotwire] the versions installed mods name could not be asked for: {}", e.toString());
            return offers;
        }
    }

    private List<UpdateOffer> makeOffers(Map<String, ModrinthClient.Version> newest, Map<String, String> hashByName,
            Map<String, String> idByName, UpdateMemory memory) {
        List<UpdateOffer> offers = new ArrayList<>();
        String loader = findLoaderVersion();
        newest.forEach((name, version) -> {
            if (version.sha512().equalsIgnoreCase(hashByName.get(name)) || version.url().isEmpty()
                    || isIgnored(version)) {
                return;
            }
            String id = idByName.getOrDefault(name, name);
            String parent = this.installed.find(id).flatMap(ModManifest::menuParent).orElse(null);

            Path own = this.installed.findFolderJarOf(id);
            if (parent != null && this.installed.find(parent).isPresent()
                    && (!idByName.containsValue(parent) || (own != null && JarLookup.carries(own, parent)))
                    && !this.installed.find(id).orElseThrow().getRelation(ModManifest.Relation.DEPENDS)
                    .containsKey(parent)) {
                id = parent;
                String running = this.installed.find(id).map(ModManifest::version).orElse("");
                if (running.isEmpty() || !ModPolicy.isNewer(version.number(), running)) {
                    return;
                }
            }

            if (parent != null && this.installed.find(parent).map(ModManifest::version)
                    .filter(running -> running.equals(version.number())).isPresent()) {
                return;
            }

            String asked = id;
            ModManifest manifest = this.installed.find(id).or(() -> this.installed.findDisabled(asked))
                    .orElse(null);

            if (manifest != null && isOlder(version.number(), manifest.version())) {
                return;
            }
            offers.add(new UpdateOffer(id, manifest == null ? id : manifest.name(),
                    manifest == null ? "" : manifest.version(), version.number(), version.changelog(),
                    version.projectId(), version.id(), version.fileName(), version.url(), version.sha512(),
                    version.size(), version.requiredProjects(), memory.findLoaderWanted(version.id(), loader)));
        });
        offers.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        LOGGER.info("[Hotwire] {} of {} mods have a newer version", offers.size(), hashByName.size());
        return offers;
    }

    public static boolean isOlder(String offered, String installed) {
        return offered.matches(PLAIN_VERSION) && installed.matches(PLAIN_VERSION)
                && ModPolicy.isNewer(installed.replaceFirst("[+].*", ""), offered.replaceFirst("[+].*", ""));
    }

    private static final String PLAIN_VERSION = "\\d+\\.\\d+\\.\\d+([+][A-Za-z0-9.+_-]*)?";

    private static String findLoaderVersion() {
        return FabricLoader.getInstance().getModContainer("fabricloader")
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
    }

    public void noteLoaderNeed(String versionId, String wanted) {
        UpdateMemory memory = UpdateMemory.read(this.findMemoryFile());
        memory.noteLoader(versionId, wanted, findLoaderVersion());
        memory.write();
    }

    public boolean isRelated(UpdateOffer one, UpdateOffer other) {
        ModGraph graph = this.installed.getGraph();
        return one.requiredProjects().contains(other.projectId())
                || other.requiredProjects().contains(one.projectId())
                || graph.getUses(one.id()).contains(other.id()) || graph.getCalls(one.id()).contains(other.id())
                || graph.getUses(other.id()).contains(one.id()) || graph.getCalls(other.id()).contains(one.id());
    }

    public List<UpdateOffer> orderByNeeds(List<UpdateOffer> picked, List<UpdateOffer> all) {
        Map<String, UpdateOffer> byId = new LinkedHashMap<>();
        all.forEach(offer -> byId.put(offer.id(), offer));
        List<UpdateOffer> out = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        for (UpdateOffer offer : picked) {
            this.place(offer, byId, placed, out, new HashSet<>());
        }
        return out;
    }

    private void place(UpdateOffer offer, Map<String, UpdateOffer> byId, Set<String> placed, List<UpdateOffer> out,
            Set<String> walking) {
        if (placed.contains(offer.id()) || !walking.add(offer.id())) {
            return;
        }
        for (String project : offer.requiredProjects()) {
            String neededId = this.idByProject.get(project);
            UpdateOffer needed = neededId == null ? null : byId.get(neededId);
            if (needed != null) {
                this.place(needed, byId, placed, out, walking);
            }
        }
        placed.add(offer.id());
        out.add(offer);
    }

    public List<Path> fetchById(String id, List<UpdateOffer> offers, Consumer<String> saying) throws IOException {
        if (ModPolicy.isBuiltIn(id)) {
            return List.of();
        }

        String parent = this.installed.find(id).flatMap(ModManifest::menuParent).orElse(null);
        String wanted = parent != null && this.installed.find(parent).isPresent() ? parent : id;
        for (UpdateOffer offer : offers) {
            if (offer.id().equals(wanted)) {
                return this.fetchWithNeeds(offer, saying);
            }
        }
        return List.of();
    }

    public List<Path> fetchWithNeeds(UpdateOffer offer, Consumer<String> saying) throws IOException {
        List<Path> jars = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        Map<String, String> pinned = offer.requiredProjects().isEmpty() ? Map.of()
                : this.client.findVersions(ModrinthClient.Kind.MOD, offer.projectId()).stream()
                        .filter(version -> version.id().equals(offer.versionId())).findFirst()
                        .map(ModrinthClient.Version::requiredVersions).orElse(Map.of());
        for (String needed : offer.requiredProjects()) {
            this.fetchNeeded(needed, pinned.get(needed), offer.name(), seen, jars, saying);
        }
        saying.accept(Lang.get("hotwire.updates.getting", offer.name(), offer.newVersion()));
        Path fetched = this.fetch(offer);
        this.installed.noteOffered(fetched, offer.id());
        jars.add(fetched);
        return jars;
    }

    private void fetchNeeded(String projectId, @Nullable String pinned, String neededBy, Set<String> seen,
            List<Path> into, Consumer<String> saying) throws IOException {
        if (!seen.add(projectId) || this.isInstalled(projectId)) {
            return;
        }
        ModrinthClient.Project project = this.client.findProject(projectId);
        if (this.isInstalled(project)) {
            return;
        }
        List<ModrinthClient.Version> versions = this.client.findVersions(ModrinthClient.Kind.MOD, projectId);
        if (versions.isEmpty()) {
            if (!this.client.isForThisLoader(projectId)) {
                return;
            }
            throw new IOException(Lang.get("hotwire.store.needs_no_version", project.title()));
        }
        ModrinthClient.Version newest = ModStore.pickNeeded(versions, pinned);
        for (String deeper : newest.requiredProjects()) {
            this.fetchNeeded(deeper, newest.requiredVersions().get(deeper), project.title(), seen, into, saying);
        }
        saying.accept(Lang.get("hotwire.updates.getting_needed", project.title(), neededBy));
        into.add(this.write(newest));
    }

    private boolean isInstalled(String projectId) {
        return this.installedProjects.contains(projectId) || (!this.installed.isDeleted(projectId)
                && (this.installed.isInstalled(projectId) || FabricLoader.getInstance().isModLoaded(projectId)));
    }

    private boolean isInstalled(ModrinthClient.Project project) {
        if (this.installed.isDeleted(project.slug())) {
            return false;
        }
        if (this.installed.isInstalled(project.slug()) || FabricLoader.getInstance().isModLoaded(project.slug())) {
            return true;
        }
        return FabricLoader.getInstance().getAllMods().stream()
                .anyMatch(mod -> mod.getMetadata().getName().equalsIgnoreCase(project.title()));
    }

    public Path fetch(UpdateOffer offer) throws IOException {
        ModrinthClient.Version version = new ModrinthClient.Version(offer.versionId(), offer.projectId(),
                offer.newVersion(), "", offer.fileName(), offer.url(), offer.sha512(), offer.size(), List.of(),
                List.of(), offer.changelog());
        try {
            return this.write(version, findUpdateFrom(this.installed, offer));
        } catch (Downloads.DownloadStop e) {
            throw e;
        } catch (IOException e) {
            LOGGER.info("[Hotwire] {} was not at {}; asking Modrinth where it is", offer.fileName(), offer.url());

            return this.write(this.client.findVersion(offer.versionId()), null);
        }
    }

    static @Nullable UpdateFrom findUpdateFrom(InstalledMods installed, UpdateOffer offer) {
        Path jar = installed.findJarOf(offer.id());
        return jar == null || !Files.isRegularFile(jar) ? null
                : new UpdateFrom(jar, offer.installedVersion(), offer.newVersion());
    }

    public Downloads getDownloads() {
        return this.downloads;
    }

    public void reportTo(Downloads downloads) {
        this.downloads = downloads;
    }

    private Path write(ModrinthClient.Version version) throws IOException {
        return this.write(version, null);
    }

    private Path write(ModrinthClient.Version version, @Nullable UpdateFrom from) throws IOException {
        Path jar = version.resolveIn(this.folder);
        Files.createDirectories(jar.getParent());
        this.client.fetchTo(version, jar, this.downloads, from);
        PrismIndex.follow(version);
        return jar;
    }
}
