package dev.moon.hotwire.fabric.store;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.engine.JarBin;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.modrinth.ModrinthClient;
import dev.moon.hotwire.modrinth.StoreModel;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.ui.Lang;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PackFolders implements StoreModel.Packs {
    private static final Logger LOGGER = LoggerFactory.getLogger(PackFolders.class);

    private static final String PART = ".part";

    private static final int BIN_WAITS = 600;
    private static final long BIN_WAIT_MILLIS = 100;

    private final ModrinthClient client;
    private final Downloads downloads;

    private final BiConsumer<String, Boolean> say;

    private final Map<ModrinthClient.Kind, Map<String, String>> files = new EnumMap<>(ModrinthClient.Kind.class);

    private final Set<Path> read = ConcurrentHashMap.newKeySet();
    private final Set<String> downloading = ConcurrentHashMap.newKeySet();

    private final Map<String, Optional<ModrinthClient.Version>> newerByStamp = new ConcurrentHashMap<>();

    private final Map<String, Own> ownByStamp = new ConcurrentHashMap<>();

    private final Map<String, String> projectByFile = new ConcurrentHashMap<>();
    private final Map<String, ModrinthClient.Project> projects = new ConcurrentHashMap<>();

    private final List<String> order = new ArrayList<>();
    private boolean orderRead;
    private static final int MOST_META_BYTES = 64 * 1024;
    private static final Pattern FORMAT_CODES = Pattern.compile("\u00A7.");

    private record Own(boolean hasIcon, String description) {
        static final Own NONE = new Own(false, "");
    }

    public PackFolders(ModrinthClient client, Downloads downloads, BiConsumer<String, Boolean> say) {
        this.client = client;
        this.downloads = downloads;
        this.say = say;
        for (ModrinthClient.Kind kind : ModrinthClient.Kind.values()) {
            this.files.put(kind, new ConcurrentHashMap<>());
        }
    }

    @Override
    public StoreModel.PackState find(ModrinthClient.Kind kind, String projectId) {
        if (this.downloading.contains(kind + projectId)) {
            return StoreModel.PackState.DOWNLOADING;
        }
        Path folder = findFolder(kind);
        if (folder == null) {
            return StoreModel.PackState.NEEDS_WORLD;
        }
        if (projectId.startsWith(StoreModel.FILE)) {
            String name = projectId.substring(StoreModel.FILE.length());
            if (!this.isThere(folder.resolve(name))) {
                return StoreModel.PackState.MISSING;
            }
            return isOn(kind, name) ? StoreModel.PackState.ON : StoreModel.PackState.OFF;
        }
        this.readOnce(kind, folder);
        String name = this.findFiles(kind).get(projectId);
        if (name == null || !this.isThere(folder.resolve(name))) {
            return StoreModel.PackState.MISSING;
        }
        return isOn(kind, name) ? StoreModel.PackState.ON : StoreModel.PackState.OFF;
    }

    private static final long PRESENCE_NANOS = 1_000_000_000L;

    private record Presence(boolean there, long at) {
    }

    private final Map<Path, Presence> presence = new ConcurrentHashMap<>();

    private boolean isThere(Path file) {
        long now = System.nanoTime();
        Presence known = this.presence.get(file);
        if (known == null || now - known.at() > PRESENCE_NANOS) {
            known = new Presence(Files.exists(file), now);
            this.presence.put(file, known);
        }
        return known.there();
    }

    private Map<String, String> findFiles(ModrinthClient.Kind kind) {
        Map<String, String> map = this.files.get(kind);
        if (map == null) {
            throw new IllegalArgumentException(kind.toString());
        }
        return map;
    }

    private static @Nullable Path findFolder(ModrinthClient.Kind kind) {
        Minecraft game = Minecraft.getInstance();
        return switch (kind) {
            case RESOURCE_PACK -> game.getResourcePackDirectory();
            case SHADER -> game.gameDirectory.toPath().resolve("shaderpacks");
            case DATA_PACK -> {
                MinecraftServer server = GameClasses.findServer(game);
                yield server == null ? null : server.getWorldPath(LevelResource.DATAPACK_DIR);
            }
            case MOD -> game.gameDirectory.toPath().resolve("mods");
        };
    }

    private void readOnce(ModrinthClient.Kind kind, Path folder) {
        if (!this.read.add(folder)) {
            return;
        }
        Thread.ofPlatform().name("hotwire-store-packs").daemon().start(() -> {
            List<Path> zips;
            try (Stream<Path> listed = Files.list(folder)) {
                zips = listed.filter(path -> path.toString().endsWith(".zip")).toList();
            } catch (IOException e) {
                return;
            }
            if (zips.isEmpty()) {
                return;
            }
            try {
                Map<String, Path> named = new LinkedHashMap<>();
                zips.forEach(zip -> named.put(String.valueOf(zip.getFileName()), zip));
                Map<String, String> hashes = FileHashes.findSha512ByName(named);
                this.client.findByHashes(hashes).forEach((name, version) -> this.findFiles(kind)
                        .put(version.projectId(), name));
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the store could not read {}: {}", folder, e.toString());
                this.read.remove(folder);
            }
        });
    }

    @Override
    public void fetch(ModrinthClient.Kind kind, String projectId, String versionId, String title) {
        Path folder = findFolder(kind);
        if (folder == null) {
            this.say.accept(Lang.get("hotwire.store.pack.needs_world"), true);
            return;
        }
        if (!this.downloading.add(kind + projectId)) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        Thread.ofPlatform().name("hotwire-store-fetch").daemon().start(() -> {
            try {
                ModrinthClient.Version version = this.client.findVersions(kind, projectId).stream()
                        .filter(one -> versionId.isEmpty() || one.id().equals(versionId)).findFirst()
                        .orElseThrow(() -> new IOException(Lang.get("hotwire.store.no_version", title)));
                String name = this.fetchInto(folder, version);
                if (kind == ModrinthClient.Kind.DATA_PACK) {
                    markOff(name);
                }
                this.findFiles(kind).put(projectId, name);
                game.execute(() -> this.say.accept(Lang.get("hotwire.store.pack.downloaded", title), false));
            } catch (Downloads.DownloadStop e) {
                LOGGER.info("[Hotwire] the download of {} was stopped", title);
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the store could not get {}: {}", title, e.toString());
                game.execute(() -> this.say.accept(Lang.get("hotwire.store.download_failed", title,
                        String.valueOf(e.getMessage())), true));
            } finally {
                this.downloading.remove(kind + projectId);
                this.presence.clear();
            }
        });
    }

    private String fetchInto(Path folder, ModrinthClient.Version version) throws IOException {
        String name = version.fileName().replaceAll("[^A-Za-z0-9._+ ()-]", "_");
        Files.createDirectories(folder);
        Path into = folder.resolve(name);
        for (int copy = 2; Files.exists(into) && !FileHashes.findSha512(into).equals(version.sha512()); copy++) {
            into = folder.resolve(number(name, copy));
        }
        this.client.fetchTo(version, into, this.downloads);
        return String.valueOf(into.getFileName());
    }

    private static String number(String name, int copy) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name + " (" + copy + ")" : name.substring(0, dot) + " (" + copy + ")" + name.substring(dot);
    }

    @Override
    public List<StoreModel.Card> listLocal(ModrinthClient.Kind kind, boolean updates) {
        this.presence.clear();
        Path folder = findFolder(kind);
        if (folder == null || !Files.isDirectory(folder)) {
            return List.of();
        }
        List<Path> found;
        try (Stream<Path> listed = Files.list(folder)) {
            found = listed.filter(PackFolders::isPackFile)
                    .sorted(Comparator.comparing(path -> String.valueOf(path.getFileName()).toLowerCase(Locale.ROOT)))
                    .toList();
        } catch (IOException e) {
            LOGGER.info("[Hotwire] the store could not list {}: {}", folder, e.toString());
            return List.of();
        }
        Map<String, Path> zips = new LinkedHashMap<>();
        found.stream().filter(Files::isRegularFile).forEach(zip -> zips.put(String.valueOf(zip.getFileName()), zip));
        Map<String, ModrinthClient.Version> newer = updates && !zips.isEmpty() ? this.findNewer(kind, zips) : Map.of();
        if (kind == ModrinthClient.Kind.RESOURCE_PACK) {
            List<String> ordered = this.findOrder(found.stream().map(file -> String.valueOf(file.getFileName()))
                    .toList());
            found = found.stream().sorted(Comparator.comparingInt(file
                    -> ordered.indexOf(String.valueOf(file.getFileName())))).toList();
        }
        List<StoreModel.Card> cards = new ArrayList<>();
        for (Path file : found) {
            String name = String.valueOf(file.getFileName());
            String title = name.toLowerCase(Locale.ROOT).endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
            String stamp = findStamp(name, file);

            Own own = kind == ModrinthClient.Kind.SHADER ? Own.NONE
                    : this.ownByStamp.computeIfAbsent(stamp, key -> readOwn(file));
            ModrinthClient.Project project = this.findProjectOf(kind, name, updates);
            String description = !own.description().isBlank() || project == null ? own.description()
                    : project.description();
            String icon = "";
            if (own.hasIcon()) {
                icon = StoreModel.LOCAL_ICON + kind.name() + "|" + stamp;
            } else if (project != null) {
                icon = project.iconUrl();
            }
            cards.add(new StoreModel.Card(new ModrinthClient.Hit(StoreModel.FILE + name, "", title, description, "",
                    -1, icon, List.of(), ""), false, newer.get(name)));
        }
        return cards;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static Own readOwn(Path file) {
        try {
            if (Files.isDirectory(file)) {
                Path meta = file.resolve("pack.mcmeta");
                boolean small = Files.isRegularFile(meta) && Files.size(meta) <= MOST_META_BYTES;
                return new Own(Files.isRegularFile(file.resolve("pack.png")),
                        small ? describe(Files.readAllBytes(meta)) : "");
            }
            try (ZipFile zip = new ZipFile(file.toFile())) {
                ZipEntry meta = zip.getEntry("pack.mcmeta");
                String description = "";
                if (meta != null) {
                    try (InputStream in = zip.getInputStream(meta)) {
                        byte[] bytes = in.readNBytes(MOST_META_BYTES + 1);
                        description = bytes.length > MOST_META_BYTES ? "" : describe(bytes);
                    }
                }
                return new Own(zip.getEntry("pack.png") != null, description);
            }
        } catch (IOException | RuntimeException e) {
            return Own.NONE;
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    static String describe(byte[] meta) {
        try {
            JsonElement root = JsonParser.parseString(new String(meta, StandardCharsets.UTF_8));
            StringBuilder words = new StringBuilder();
            collectWords(root.getAsJsonObject().getAsJsonObject("pack").get("description"), words);
            return FORMAT_CODES.matcher(words).replaceAll("").replace('\n', ' ').strip();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static void collectWords(@Nullable JsonElement part, StringBuilder into) {
        if (part == null) {
            return;
        }
        if (part.isJsonPrimitive()) {
            into.append(part.getAsString());
        } else if (part.isJsonArray()) {
            part.getAsJsonArray().forEach(one -> collectWords(one, into));
        } else if (part.isJsonObject()) {
            collectWords(part.getAsJsonObject().get("text"), into);
            collectWords(part.getAsJsonObject().get("extra"), into);
        }
    }

    @Override
    public byte @Nullable [] readIcon(String icon) {
        String[] parts = icon.substring(StoreModel.LOCAL_ICON.length()).split("\\|", -1);
        if (parts.length < 4) {
            return null;
        }
        try {
            Path folder = findFolder(ModrinthClient.Kind.valueOf(parts[0]));
            String name = String.join("|", List.of(parts).subList(1, parts.length - 2));
            if (folder == null) {
                return null;
            }
            Path file = folder.resolve(name);
            if (!folder.equals(file.getParent())) {
                return null;
            }
            if (Files.isDirectory(file)) {
                Path picture = file.resolve("pack.png");
                return Files.size(picture) > ModrinthClient.MOST_PICTURE_BYTES ? null : Files.readAllBytes(picture);
            }
            try (ZipFile zip = new ZipFile(file.toFile())) {
                ZipEntry picture = zip.getEntry("pack.png");
                if (picture == null) {
                    return null;
                }
                try (InputStream in = zip.getInputStream(picture)) {
                    byte[] bytes = in.readNBytes(ModrinthClient.MOST_PICTURE_BYTES + 1);
                    return bytes.length > ModrinthClient.MOST_PICTURE_BYTES ? null : bytes;
                }
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private ModrinthClient.@Nullable Project findProjectOf(ModrinthClient.Kind kind, String name, boolean ask) {
        String id = this.projectByFile.get(kind + "/" + name);
        if (id == null) {
            return null;
        }
        ModrinthClient.Project known = this.projects.get(id);
        if (known == null && ask) {
            try {
                known = this.client.findProject(id);
                this.projects.put(id, known);
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the store could not ask of {}: {}", name, e.toString());
            }
        }
        return known;
    }

    private synchronized List<String> findOrder(List<String> names) {
        if (!this.orderRead) {
            this.orderRead = true;
            try {
                Path saved = findOrderFile();
                if (Files.isRegularFile(saved)) {
                    this.order.addAll(AtomicFiles.readAllLines(saved));
                }
            } catch (IOException e) {
                LOGGER.info("[Hotwire] the packs' order could not be read: {}", e.toString());
            }
        }
        List<String> ordered = new ArrayList<>(this.order.stream().filter(names::contains).distinct().toList());
        List<String> on = new ArrayList<>(Minecraft.getInstance().getResourcePackRepository().getSelectedIds());
        Collections.reverse(on);
        List<String> rest = new ArrayList<>(names);
        rest.removeAll(ordered);
        on.stream().filter(id -> id.startsWith("file/")).map(id -> id.substring(5)).filter(rest::contains)
                .forEach(ordered::add);
        rest.removeAll(ordered);
        ordered.addAll(rest);
        return ordered;
    }

    private static Path findOrderFile() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("hotwire").resolve("pack-order.txt");
    }

    private synchronized void saveOrder(List<String> ordered) {
        this.order.clear();
        this.order.addAll(ordered);
        try {
            Files.createDirectories(findOrderFile().getParent());
            AtomicFiles.writeString(findOrderFile(), String.join("\n", ordered));
        } catch (IOException e) {
            LOGGER.info("[Hotwire] the packs' order could not be saved: {}", e.toString());
        }
    }

    private static List<String> listPackNames() {
        Path folder = findFolder(ModrinthClient.Kind.RESOURCE_PACK);
        if (folder == null || !Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> listed = Files.list(folder)) {
            return listed.filter(PackFolders::isPackFile).map(file -> String.valueOf(file.getFileName()))
                    .sorted(Comparator.comparing(name -> name.toLowerCase(Locale.ROOT))).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    @Override
    public void move(ModrinthClient.Kind kind, String name, String other) {
        if (kind != ModrinthClient.Kind.RESOURCE_PACK) {
            return;
        }
        List<String> ordered = new ArrayList<>(this.findOrder(listPackNames()));
        int to = ordered.indexOf(other);
        if (to < 0 || !ordered.remove(name)) {
            return;
        }
        ordered.add(to, name);
        this.saveOrder(ordered);
    }

    @Override
    public void applyOrder(ModrinthClient.Kind kind) {
        if (kind != ModrinthClient.Kind.RESOURCE_PACK) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        PackRepository packs = game.getResourcePackRepository();
        if (putInOrder(packs, this.findOrder(listPackNames()))) {
            game.options.updateResourcePacks(packs);
        }
    }

    private static boolean putInOrder(PackRepository packs, List<String> ordered) {
        List<String> chosen = new ArrayList<>(packs.getSelectedIds());
        List<String> files = new ArrayList<>(chosen.stream().filter(id -> id.startsWith("file/")).toList());
        files.sort(Comparator.comparingInt((String id) -> ordered.indexOf(id.substring(5))).reversed());
        List<String> placed = new ArrayList<>();
        int next = 0;
        for (String id : chosen) {
            placed.add(id.startsWith("file/") ? files.get(next++) : id);
        }
        if (placed.equals(chosen)) {
            return false;
        }
        packs.setSelected(placed);
        return true;
    }

    private static boolean isPackFile(Path file) {
        String name = String.valueOf(file.getFileName()).toLowerCase(Locale.ROOT);
        if (name.startsWith(".") || name.endsWith(PART)) {
            return false;
        }
        return Files.isDirectory(file) || name.endsWith(".zip");
    }

    private Map<String, ModrinthClient.Version> findNewer(ModrinthClient.Kind kind, Map<String, Path> zips) {
        Map<String, String> stamps = new LinkedHashMap<>();
        Map<String, Path> unasked = new LinkedHashMap<>();
        zips.forEach((name, zip) -> {
            String stamp = findStamp(name, zip);
            stamps.put(name, stamp);
            if (!this.newerByStamp.containsKey(stamp)) {
                unasked.put(name, zip);
            }
        });
        if (!unasked.isEmpty()) {
            Map<String, ModrinthClient.Version> found = this.askNewer(kind, unasked);
            if (found != null) {
                unasked.keySet().forEach(name -> this.newerByStamp.put(stamps.get(name),
                        Optional.ofNullable(found.get(name))));
            }
        }
        Map<String, ModrinthClient.Version> out = new LinkedHashMap<>();
        stamps.forEach((name, stamp) -> this.newerByStamp.getOrDefault(stamp, Optional.empty())
                .ifPresent(version -> out.put(name, version)));
        return out;
    }

    private static String findStamp(String name, Path zip) {
        try {
            return name + "|" + Files.size(zip) + "|" + Files.getLastModifiedTime(zip).toMillis();
        } catch (IOException e) {
            return name;
        }
    }

    private @Nullable Map<String, ModrinthClient.Version> askNewer(ModrinthClient.Kind kind, Map<String, Path> zips) {
        try {
            Map<String, String> hashes = FileHashes.findSha512ByName(zips);
            Map<String, ModrinthClient.Version> known = this.client.findByHashes(hashes);
            Map<String, String> released = new LinkedHashMap<>();
            Map<String, String> testing = new LinkedHashMap<>();
            known.forEach((name, version) -> (version.type().equals("release") ? released : testing)
                    .put(name, hashes.get(name)));
            known.forEach((name, version) -> this.projectByFile.put(kind + "/" + name, version.projectId()));
            Map<String, ModrinthClient.Version> out = new LinkedHashMap<>();
            if (!released.isEmpty()) {
                out.putAll(this.client.findNewest(released, List.of("release"), kind));
            }
            if (!testing.isEmpty()) {
                out.putAll(this.client.findNewest(testing, List.of("release", "beta", "alpha"), kind));
            }
            out.entrySet().removeIf(entry -> {
                ModrinthClient.Version was = known.get(entry.getKey());
                return was == null || was.id().equals(entry.getValue().id())
                        || entry.getValue().published().compareTo(was.published()) <= 0;
            });
            return out;
        } catch (IOException | RuntimeException e) {
            LOGGER.info("[Hotwire] the store could not ask for newer {}: {}", kind, e.toString());
            return null;
        }
    }

    @Override
    public void update(ModrinthClient.Kind kind, String name, ModrinthClient.Version version, Runnable done) {
        Path folder = findFolder(kind);
        String key = kind + StoreModel.FILE + name;
        if (folder == null || !this.downloading.add(key)) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        Thread.ofPlatform().name("hotwire-store-update").daemon().start(() -> {
            try {
                String fresh = this.fetchInto(folder, version);
                game.execute(() -> {
                    this.downloading.remove(key);
                    this.swap(kind, folder, name, fresh, done);
                    this.presence.clear();
                });
            } catch (Downloads.DownloadStop e) {
                this.downloading.remove(key);
                LOGGER.info("[Hotwire] the update of {} was stopped", name);
            } catch (IOException | RuntimeException e) {
                this.downloading.remove(key);
                LOGGER.info("[Hotwire] the store could not update {}: {}", name, e.toString());
                game.execute(() -> this.say.accept(Lang.get("hotwire.store.download_failed", name,
                        String.valueOf(e.getMessage())), true));
            }
        });
    }

    private void swap(ModrinthClient.Kind kind, Path folder, String old, String fresh, Runnable done) {
        Path was = folder.resolve(old);
        try {
            if (isOn(kind, old)) {
                if (kind == ModrinthClient.Kind.RESOURCE_PACK) {
                    replaceResourcePack(old, fresh);
                } else if (kind == ModrinthClient.Kind.SHADER) {
                    toggleShader(fresh, true);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.info("[Hotwire] {} could not take {}'s place: {}", fresh, old, e.toString());
            this.say.accept(Lang.get("hotwire.store.pack.failed", fresh, String.valueOf(e.getMessage())), true);
            done.run();
            return;
        }
        Thread.ofPlatform().name("hotwire-store-bin").daemon().start(() -> {
            try {
                for (int waited = 0; waited < BIN_WAITS && Spellings.openOverlay() != null; waited++) {
                    Thread.sleep(BIN_WAIT_MILLIS);
                }
                LOGGER.info("[Hotwire] {} went to {} for {}", old, JarBin.throwAway(was), fresh);
            } catch (IOException e) {
                LOGGER.info("[Hotwire] {} stays beside {}: {}", old, fresh, e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Minecraft.getInstance().execute(done);
        });
        this.say.accept(Lang.get("hotwire.store.pack.updated", fresh), false);
    }

    private static void replaceResourcePack(String old, String fresh) {
        Minecraft game = Minecraft.getInstance();
        PackRepository packs = game.getResourcePackRepository();
        packs.reload();
        List<String> chosen = new ArrayList<>(packs.getSelectedIds());
        chosen.replaceAll(id -> id.equals("file/" + old) ? "file/" + fresh : id);
        packs.setSelected(chosen);
        game.options.updateResourcePacks(packs);
    }

    @Override
    public @Nullable CompletableFuture<StoreModel.PackEnd> addFile(ModrinthClient.@Nullable Kind wanted, Path file) {
        ModrinthClient.Kind kind = findKindOf(file);
        Path folder = kind == null || (wanted != null && wanted != kind) ? null : findFolder(kind);
        if (folder == null) {
            return null;
        }
        String shown = String.valueOf(file.getFileName());
        CompletableFuture<Boolean> copied = new CompletableFuture<>();
        Thread.ofPlatform().name("hotwire-store-add").daemon().start(() -> {
            try {
                copied.complete(copyIn(file, folder));
                this.presence.clear();
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] {} could not be copied into {}: {}", file, folder, e.toString());
                copied.completeExceptionally(e);
            }
        });
        return copied.handleAsync((fresh, failure) -> this.tell(failure == null, failure == null
                ? Lang.get(fresh ? "hotwire.store.pack.added" : "hotwire.store.pack.already", shown)
                : Lang.get("hotwire.store.pack.add_failed", shown, String.valueOf(failure.getMessage()))),
                Minecraft.getInstance());
    }

    private StoreModel.PackEnd tell(boolean ok, String said) {
        this.say.accept(said, !ok);
        return new StoreModel.PackEnd(ok, said);
    }

    static ModrinthClient.@Nullable Kind findKindOf(Path file) {
        if (Files.isDirectory(file)) {
            if (Files.isDirectory(file.resolve("shaders"))) {
                return ModrinthClient.Kind.SHADER;
            }
            return Files.isRegularFile(file.resolve("pack.mcmeta")) && Files.isDirectory(file.resolve("assets"))
                    ? ModrinthClient.Kind.RESOURCE_PACK : null;
        }
        if (!String.valueOf(file.getFileName()).toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return null;
        }
        boolean shaders = false;
        boolean mcmeta = false;
        boolean assets = false;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                String entry = entries.nextElement().getName();
                shaders |= entry.startsWith("shaders/");
                mcmeta |= entry.equals("pack.mcmeta");
                assets |= entry.startsWith("assets/");
            }
        } catch (IOException e) {
            return null;
        }
        if (shaders) {
            return ModrinthClient.Kind.SHADER;
        }
        return mcmeta && assets ? ModrinthClient.Kind.RESOURCE_PACK : null;
    }

    private static boolean copyIn(Path file, Path folder) throws IOException {
        Files.createDirectories(folder);
        String name = String.valueOf(file.getFileName());
        boolean tree = Files.isDirectory(file);
        Path into = folder.resolve(name);
        for (int copy = 2; Files.exists(into); copy++) {
            if (Files.isSameFile(into, file) || (!tree && Files.isRegularFile(into)
                    && FileHashes.findSha512(into).equals(FileHashes.findSha512(file)))) {
                return false;
            }
            into = folder.resolve(number(name, copy));
        }
        Path part = folder.resolve(into.getFileName() + PART);
        if (tree) {
            try (Stream<Path> walked = Files.walk(file)) {
                for (Path from : (Iterable<Path>) walked::iterator) {
                    Path to = part.resolve(file.relativize(from).toString());
                    if (Files.isDirectory(from)) {
                        Files.createDirectories(to);
                    } else {
                        AtomicFiles.copy(from, to);
                    }
                }
            }
        } else {
            AtomicFiles.copy(file, part);
        }
        AtomicFiles.rename(part, into);
        return true;
    }

    @Override
    public CompletableFuture<StoreModel.PackEnd> toggle(ModrinthClient.Kind kind, String projectId) {
        String name = projectId.startsWith(StoreModel.FILE) ? projectId.substring(StoreModel.FILE.length())
                : this.findFiles(kind).get(projectId);
        if (name == null || kind == ModrinthClient.Kind.MOD) {
            return CompletableFuture.completedFuture(new StoreModel.PackEnd(false,
                    Lang.get("hotwire.api.pack.unchanged", projectId)));
        }
        boolean on = !isOn(kind, name);
        CompletableFuture<Void> switched = CompletableFuture.completedFuture(null);
        try {
            switch (kind) {
                case RESOURCE_PACK -> this.toggleResourcePack(name, on);
                case SHADER -> toggleShader(name, on);
                default -> switched = toggleDataPack(name, on);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            switched = CompletableFuture.failedFuture(e);
        }
        return switched.handleAsync((any, failure) -> {
            if (failure == null) {
                return this.tell(true, Lang.get(on ? "hotwire.store.pack.turned_on" : "hotwire.store.pack.turned_off",
                        name));
            }
            Throwable cause = failure instanceof CompletionException && failure.getCause() != null
                    ? failure.getCause() : failure;
            LOGGER.info("[Hotwire] {} could not be switched: {}", name, cause.toString());
            return this.tell(false, kind == ModrinthClient.Kind.SHADER && findIris() == null
                    ? Lang.get("hotwire.store.pack.shader_needs_iris")
                    : Lang.get("hotwire.store.pack.failed", name, String.valueOf(cause.getMessage())));
        }, Minecraft.getInstance());
    }

    private static boolean isOn(ModrinthClient.Kind kind, String name) {
        Minecraft game = Minecraft.getInstance();
        return switch (kind) {
            case RESOURCE_PACK -> game.getResourcePackRepository().getSelectedIds().contains("file/" + name);
            case DATA_PACK -> {
                MinecraftServer server = GameClasses.findServer(game);
                yield server != null && server.getPackRepository().getSelectedIds().contains("file/" + name);
            }
            case SHADER -> isShaderOn(name);
            case MOD -> false;
        };
    }

    private void toggleResourcePack(String name, boolean on) {
        Minecraft game = Minecraft.getInstance();
        PackRepository packs = game.getResourcePackRepository();
        List<String> ordered = this.findOrder(listPackNames());
        this.saveOrder(ordered);
        packs.reload();
        String id = "file/" + name;
        boolean changed = on ? packs.addPack(id) : packs.removePack(id);
        if (!changed) {
            throw new IllegalStateException("the game has no pack " + id);
        }
        putInOrder(packs, ordered);
        game.options.updateResourcePacks(packs);
    }

    private static CompletableFuture<Void> lastDataSwitch = CompletableFuture.completedFuture(null);
    private static WeakReference<MinecraftServer> switchedIn = new WeakReference<>(null);

    private static synchronized CompletableFuture<Void> toggleDataPack(String name, boolean on) {
        MinecraftServer server = GameClasses.findServer(Minecraft.getInstance());
        if (server == null) {
            throw new IllegalStateException("no world is open");
        }
        CompletableFuture<Void> before = server.equals(switchedIn.get()) ? lastDataSwitch
                : CompletableFuture.completedFuture(null);
        switchedIn = new WeakReference<>(server);
        lastDataSwitch = before.handle((any, failure) -> server.getPackRepository()).thenComposeAsync(
                packs -> switchDataPack(server, packs, "file/" + name, on), server);
        return lastDataSwitch;
    }

    private static CompletableFuture<Void> switchDataPack(MinecraftServer server, PackRepository packs, String id,
            boolean on) {
        packs.reload();
        if (on && !packs.isAvailable(id)) {
            throw new IllegalStateException("the game has no pack " + id);
        }
        Set<String> chosen = new LinkedHashSet<>(packs.getSelectedIds());
        boolean changed = on ? chosen.add(id) : chosen.remove(id);
        return changed ? server.reloadResources(chosen) : CompletableFuture.completedFuture(null);
    }

    private static void markOff(String name) {
        MinecraftServer server = GameClasses.findServer(Minecraft.getInstance());
        if (server == null) {
            return;
        }
        String id = "file/" + name;
        server.execute(() -> {
            server.getPackRepository().reload();
            WorldDataConfiguration was = server.getWorldData().getDataConfiguration();
            if (was.dataPacks().getEnabled().contains(id) || was.dataPacks().getDisabled().contains(id)) {
                return;
            }
            List<String> off = new ArrayList<>(was.dataPacks().getDisabled());
            off.add(id);
            server.getWorldData().setDataConfiguration(new WorldDataConfiguration(
                    new DataPackConfig(was.dataPacks().getEnabled(), off), was.enabledFeatures()));
        });
    }

    static @Nullable Class<?> findIris() {
        String mod = TripwireSites.findModOfClass("net/irisshaders/iris/Iris");
        if (mod != null && Tripwire.isWatched(mod)) {
            return null;
        }
        Class<?> iris;
        try {
            iris = Class.forName("net.irisshaders.iris.Iris", false, PackFolders.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
        String added = mod == null ? Owners.findModOf(iris) : null;
        return added != null && Tripwire.isWatched(added) ? null : iris;
    }

    static @Nullable Object findIrisConfig() throws ReflectiveOperationException {
        Class<?> iris = findIris();
        return iris == null ? null : iris.getMethod("getIrisConfig").invoke(null);
    }

    private static boolean isShaderOn(String name) {
        try {
            Object config = findIrisConfig();
            if (config == null || !Boolean.TRUE.equals(config.getClass().getMethod("areShadersEnabled")
                    .invoke(config))) {
                return false;
            }
            return config.getClass().getMethod("getShaderPackName").invoke(config) instanceof Optional<?> chosen
                    && chosen.map(name::equals).orElse(false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static void toggleShader(String name, boolean on) throws ReflectiveOperationException {
        Class<?> iris = findIris();
        Object config = findIrisConfig();
        if (iris == null || config == null) {
            throw new IllegalStateException("Iris is not installed");
        }
        if (on) {
            config.getClass().getMethod("setShaderPackName", String.class).invoke(config, name);
        }
        config.getClass().getMethod("setShadersEnabled", boolean.class).invoke(config, on);
        config.getClass().getMethod("save").invoke(config);
        iris.getMethod("reload").invoke(null);
    }
}
