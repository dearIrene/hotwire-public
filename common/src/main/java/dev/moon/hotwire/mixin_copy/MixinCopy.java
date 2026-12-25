package dev.moon.hotwire.mixin_copy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.SoftReference;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MixinCopy implements AutoCloseable {
    public record Decorations(Map<String, String> modIds, Map<String, Integer> levels, Map<String, Integer> orders) {
        public static final Decorations NONE = new Decorations(Map.of(), Map.of(), Map.of());

        public Decorations {
            modIds = Map.copyOf(modIds);
            levels = Map.copyOf(levels);
            orders = Map.copyOf(orders);
        }
    }

    private static final String REFUSED_PREFIX = "Failed to select mixin config: ";
    private static final ThreadLocal<@Nullable String> REFUSED_CONFIG = new ThreadLocal<>();

    private static final Pattern UNREAD_CONFIG = Pattern.compile("^Mixin could not read the config (\\S+): ");

    private static final Pattern SKIPPED_MIXIN = Pattern.compile(
            "^Mixin \\S+ for mod \\S+ failed [^:\\s]+:(\\S+) from mod \\S+ -> (\\S+): ");
    private static final Set<String> SKIPPED = ConcurrentHashMap.newKeySet();

    private static final Map<String, String> REFUSED = new ConcurrentHashMap<>();

    private static final Pattern REDIRECTED = Pattern.compile(
            "Skipping (\\S+:\\S+) from mod \\S+->.* already redirected by \\S+ from mod ([^\\s>]+)->");

    private static final Map<String, String> REDIRECTED_BY = new ConcurrentHashMap<>();

    private volatile boolean coldOnly;

    private record Copy(URLClassLoader loader, Function<Object[], Object[]> mixer, Consumer<Boolean> reset) {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(MixinCopy.class);
    private static final String SERVICE = "mixin.service";
    private static final String BOOTSTRAP = "mixin.bootstrapService";
    private static final String COPY = MixinCopy.class.getPackageName() + ".copy.";

    private static final Object BOOTING = new Object();
    private static int swapped;
    private static @Nullable String gameService;
    private static @Nullable String gameBootstrap;

    private static final ConcurrentLinkedDeque<Span> SPANS = new ConcurrentLinkedDeque<>();
    private static final int SPAN_COUNT = 8;
    private static final Set<Span> MIXING = ConcurrentHashMap.newKeySet();

    private record Span(String thread, long from, long to) {
        boolean holds(String name, long millis) {
            return this.thread.equals(name) && millis >= this.from && millis <= this.to;
        }
    }
    private static @Nullable Path copyJar;

    private static final ThreadLocal<@Nullable Set<String>> READ_IN_MIX = new ThreadLocal<>();
    private volatile byte @Nullable [] recipe;

    private volatile List<Path> mixinJars;
    private volatile List<String> extensions = List.of();
    private static final String STANDARD_EXTRAS = "com.llamalad7.mixinextras.";

    private static final List<String> ADDED_EXTENSIONS = List.of("com.bawnorton.mixinsquared.MixinSquaredBootstrap");
    private static final Set<String> KNOWN_EXTENSIONS = Set.of("com.llamalad7.mixinextras.MixinExtrasBootstrap",
            "com.bawnorton.mixinsquared.MixinSquaredBootstrap", "gg.essential.lib.mixinextras.MixinExtrasBootstrap");
    private volatile String running = STANDARD_EXTRAS;
    private final ClassLoader live;
    private final List<String> sharedPackages;
    private final String sessionId;
    private final String side;
    private volatile Decorations decorations;

    private volatile @Nullable String obfuscationContext;

    private volatile @Nullable String compatibility;
    private final Function<String, byte @Nullable []> more;
    private volatile ExtensionFolder folding = ExtensionFolder.NONE;

    private volatile @Nullable Supplier<Object> loaderViews;

    private final Function<String, @Nullable Object> livePlugins;
    private final BiFunction<String, String, @Nullable Object> liveMixins;

    private final Map<String, SoftReference<byte[]>> read = new ConcurrentHashMap<>();
    private final Map<String, byte[]> replaced = new ConcurrentHashMap<>();
    private final AtomicInteger readChanges = new AtomicInteger();
    private static final ThreadLocal<Map<String, byte[]>> REPLACING = new ThreadLocal<>();

    private final Map<String, Integer> missing = new ConcurrentHashMap<>();

    private final AtomicInteger paths = new AtomicInteger();

    private static final String DEFAULT_REFMAP = "mixin.refmap.json";

    @SuppressWarnings("ArrayRecordComponent")
    private record DefaultRefmap(int paths, byte @Nullable [] bytes) {
    }

    private volatile @Nullable DefaultRefmap defaultRefmap;

    private final List<Copy> reusable = new ArrayList<>();
    private int generation;

    private int readings;
    private boolean stale;

    private volatile boolean modJar;

    private static final int MAX_REUSABLE = 1;

    public MixinCopy(List<Path> mixinJars, ClassLoader live, List<String> sharedPackages, String sessionId,
            Function<String, byte @Nullable []> more, String side, Decorations decorations,
            Function<String, @Nullable Object> livePlugins,
            BiFunction<String, String, @Nullable Object> liveMixins) {
        this.livePlugins = livePlugins;
        this.liveMixins = liveMixins;
        this.side = side;
        this.decorations = decorations;
        this.more = name -> {
            Set<String> reading = READ_IN_MIX.get();
            if (reading != null) {
                reading.add(name);
            }
            return this.findBytes(name, more);
        };
        this.mixinJars = List.copyOf(mixinJars);
        this.live = live;
        this.sharedPackages = List.copyOf(sharedPackages);
        this.sessionId = sessionId;
    }

    public void markClassPathChanged() {
        this.paths.incrementAndGet();
        this.takeAddedExtensions();
    }

    private void takeAddedExtensions() {
        for (String bootstrap : ADDED_EXTENSIONS) {
            if (this.extensions.contains(bootstrap)) {
                continue;
            }
            URL found = this.live.getResource(bootstrap.replace('.', '/') + ".class");
            Path jar = found == null ? null : findJarOf(found);
            if (jar == null || this.mixinJars.contains(jar)) {
                continue;
            }
            synchronized (BOOTING) {
                List<Path> jars = new ArrayList<>(this.mixinJars);
                jars.add(jar);
                this.modJar = true;
                this.mixinJars = List.copyOf(jars);

                if (!this.extensions.isEmpty()) {
                    List<String> started = new ArrayList<>(this.extensions);
                    started.add(bootstrap);
                    this.extensions = List.copyOf(started);
                }
                this.recipe = null;
                this.discard();
            }
            LOGGER.info("[Hotwire] Mixin's copy starts {} from {} from now on, as an add brought it", bootstrap,
                    jar.getFileName());
        }
    }

    public static Path toJarFile(URI source) {
        String text = source.toString();
        if (text.startsWith("jar:")) {
            int end = text.indexOf("!/");
            String outer = text.substring("jar:".length(), end < 0 ? text.length() : end);
            if (outer.startsWith("file:")) {
                return Path.of(URI.create(outer));
            }
        }
        return Path.of(source);
    }

    static @Nullable Path findJarOf(URL found) {
        String text = found.toString();
        int end = text.indexOf("!/");
        if (!text.startsWith("jar:") || end < 0) {
            return null;
        }
        try {
            return Path.of(new URI(text.substring("jar:".length(), end)));
        } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException e) {
            return null;
        }
    }

    public int findClassPathChanges() {
        return this.paths.get();
    }

    private byte @Nullable [] findBytes(String name, Function<String, byte @Nullable []> more) {
        Map<String, byte[]> coming = REPLACING.get();
        byte[] next = coming == null ? null : coming.get(name);
        if (next != null) {
            return next;
        }
        byte[] updated = this.replaced.get(name);
        if (updated != null) {
            return updated;
        }
        SoftReference<byte[]> known = this.read.get(name);
        byte[] cached = known == null ? null : known.get();
        if (cached != null) {
            return cached;
        }
        int paths = this.paths.get();
        if (Integer.valueOf(paths).equals(this.missing.get(name)) || this.folding.isFolded(name)) {
            return null;
        }
        int changes = this.readChanges.get();
        byte[] found = more.apply(name);
        if (found == null) {
            this.missing.put(name, paths);
            if (this.readChanges.get() != changes) {
                this.missing.remove(name, paths);
            }
            return null;
        }
        byte[] folded = this.folding.fold(found);

        SoftReference<byte[]> entry = new SoftReference<>(folded);
        this.read.put(name, entry);
        if (this.readChanges.get() != changes) {
            this.read.remove(name, entry);
        }
        return folded;
    }

    public byte[] getRecipe() {
        byte[] known = this.recipe;
        if (known != null) {
            return known;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");

            OutputStream into = new DigestOutputStream(OutputStream.nullOutputStream(), digest);
            Files.copy(copyJar(), into);
            for (Path jar : this.mixinJars) {
                Files.copy(jar, into);
            }

            digest.update(("entry format " + ENTRY_FORMAT).getBytes(StandardCharsets.UTF_8));
            digest.update(this.side.getBytes(StandardCharsets.UTF_8));

            if (!this.running.equals(STANDARD_EXTRAS) || !KNOWN_EXTENSIONS.containsAll(this.extensions)) {
                digest.update(("mixinextras " + this.running + " " + String.join(",", this.extensions))
                        .getBytes(StandardCharsets.UTF_8));
            }

            known = digest.digest();
        } catch (IOException | MixinCopyException | NoSuchAlgorithmException e) {
            known = new byte[0];
        }
        this.recipe = known;
        return known;
    }

    static final int ENTRY_FORMAT = 5;

    static boolean isEntryCode(String name) {
        return name.startsWith("dev/moon/hotwire/mixin_copy/") || name.startsWith("dev/moon/hotwire/cache/")
                || name.startsWith("dev/moon/hotwire/redefine/ClassPacks")
                || name.startsWith("dev/moon/hotwire/redefine/MixedCache")
                || name.startsWith("dev/moon/hotwire/redefine/CachedMixes");
    }

    static byte[] stripDebug(byte[] bytes) {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(bytes).accept(writer, ClassReader.SKIP_DEBUG);
        return writer.toByteArray();
    }

    public String findDecoration(String config) {
        Decorations now = this.decorations;
        return now.modIds().get(config) + "|" + now.levels().get(config) + "|" + now.orders().get(config);
    }

    public Map<String, byte @Nullable []> findReadBytes(Set<String> read) {
        Map<String, byte @Nullable []> found = new TreeMap<>();
        for (String name : read) {
            found.put(name, this.findBytes(name, this.more));
        }
        return found;
    }

    public String getSide() {
        return this.side;
    }

    public int findReadChanges() {
        return this.readChanges.get() + this.paths.get();
    }

    public byte @Nullable [] findReadable(String name) {
        return this.more.apply(name);
    }

    public void startReplacing(Map<String, byte[]> classes) {
        this.readChanges.incrementAndGet();
        REPLACING.set(classes);
    }

    public void endReplacing() {
        REPLACING.remove();
        this.readChanges.incrementAndGet();
    }

    public void replace(Map<String, byte[]> classes) {
        this.readChanges.incrementAndGet();
        this.replaced.putAll(classes);

        this.readChanges.incrementAndGet();
        this.defaultRefmap = null;
        this.markStale();
    }

    public void restore(Set<String> names, Map<String, byte[]> before) {
        names.forEach(this.replaced::remove);
        this.replace(before);
    }

    public void readAgain() {
        this.readChanges.incrementAndGet();
        this.read.clear();
        this.missing.clear();
        this.defaultRefmap = null;
        this.markStale();
    }

    private void markStale() {
        synchronized (BOOTING) {
            this.readings++;
            this.stale = true;
            if (this.modJar) {
                this.discard();
            }
        }
    }

    public void holdModJar() {
        this.modJar = true;
    }

    public void bootWith(List<String> extensions, String running) {
        this.extensions = List.copyOf(extensions);
        this.running = running;
        this.recipe = null;
    }

    public void viewLoaderBy(Supplier<Object> views) {
        this.loaderViews = views;
    }

    public void foldInto(ExtensionFolder folding) {
        this.folding = folding;
    }

    public void learn(Decorations more) {
        Map<String, String> modIds = new HashMap<>(this.decorations.modIds());
        Map<String, Integer> levels = new HashMap<>(this.decorations.levels());
        modIds.putAll(more.modIds());
        levels.putAll(more.levels());
        this.decorations = new Decorations(modIds, levels, this.decorations.orders());
    }

    public record MixResult(Map<String, byte[]> classes, Map<String, String> argsShapes,
            Map<String, byte[]> generated, Set<String> read, Map<String, Boolean> answers) {
        public MixResult {
            classes = Map.copyOf(classes);
            argsShapes = Map.copyOf(argsShapes);
            generated = Map.copyOf(generated);
            read = Set.copyOf(read);
            answers = Map.copyOf(answers);
        }

        public MixResult(Map<String, byte[]> classes, Map<String, String> argsShapes, Map<String, byte[]> generated,
                Set<String> read) {
            this(classes, argsShapes, generated, read, Map.of());
        }
    }

    public interface MixWatch {
        void onMixed(Map<String, byte[]> classes, Map<String, byte[]> resources, List<String> configs,
                Map<String, byte[]> mixed);
    }

    private static volatile @Nullable MixWatch watch;

    public static void watchMixes(@Nullable MixWatch watching) {
        watch = watching;
    }

    public Map<String, byte[]> mix(Set<String> targets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configs) throws MixinCopyException {
        return this.mixAll(targets, classes, resources, configs).classes();
    }

    public void remapWith(@Nullable String obfuscationContext) {
        this.obfuscationContext = obfuscationContext;
    }

    public void setLevel(@Nullable String compatibility) {
        this.compatibility = compatibility;
    }

    public MixResult mixAll(Set<String> targets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configs) throws MixinCopyException {
        return this.mixAll(targets, classes, resources, configs, () -> false);
    }

    public MixResult mixAll(Set<String> targets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        return this.mixAll(targets, targets, classes, resources, configs, stop);
    }

    public MixResult mixAll(Set<String> targets, Set<String> whole, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        Set<String> reading = new HashSet<>();
        READ_IN_MIX.set(reading);
        swapProperties();
        Span span = new Span(Thread.currentThread().getName(), System.currentTimeMillis(), Long.MAX_VALUE);
        MIXING.add(span);
        try {
            long start = System.nanoTime();
            int opened;
            int readings;
            boolean readAgain;
            Copy copy;

            boolean replacing = REPLACING.get() != null;
            synchronized (BOOTING) {
                opened = this.generation;
                readings = replacing ? -1 : this.readings;
                readAgain = this.stale || replacing;
                copy = this.coldOnly || this.reusable.isEmpty() ? null : this.reusable.removeLast();
                this.stale = false;
            }
            copy = copy == null ? null : this.reset(copy, readAgain);
            boolean reused = copy != null;
            long reset = System.nanoTime();
            if (copy == null) {
                copy = this.open();
            }
            long loaded = System.nanoTime();
            REFUSED_CONFIG.remove();
            configs.forEach(REFUSED::remove);
            Object[] answer = this.mixIn(copy, targets, whole, classes, resources, configs, stop);
            String refused = REFUSED_CONFIG.get();
            REFUSED_CONFIG.remove();
            if (reused && refused != null) {
                LOGGER.info("[Hotwire] Mixin's reused copy refused a config ({}); a fresh copy mixes instead, and"
                        + " each mix from now on", refused);
                this.coldOnly = true;
                this.discard(copy);
                copy = this.open();
                reused = false;
                configs.forEach(REFUSED::remove);
                answer = this.mixIn(copy, targets, whole, classes, resources, configs, stop);
                REFUSED_CONFIG.remove();
            }
            if (this.coldOnly) {
                this.discard(copy);
            } else {
                this.giveBack(copy, opened, readings);
            }
            @SuppressWarnings("unchecked")
            Map<String, byte[]> mixed = Map.copyOf((Map<String, byte[]>) answer[0]);
            long[] stages = (long[]) answer[1];
            @SuppressWarnings("unchecked")
            Map<String, String> argsShapes = (Map<String, String>) answer[2];
            @SuppressWarnings("unchecked")
            Map<String, byte[]> generated = (Map<String, byte[]>) answer[3];
            @SuppressWarnings("unchecked")
            Map<String, Boolean> answers = (Map<String, Boolean>) answer[4];

            @SuppressWarnings("unchecked")
            Set<String> plugins = (Set<String>) answer[5];
            reading.addAll(plugins);
            LOGGER.info("[Hotwire] Mixin's {} copy mixed {} classes with {} configs in {} ms (reset {}, load {}, "
                    + "start {}, read {}, prepare {}, patch {})", reused ? "reused" : "fresh", targets.size(),
                    configs.size(), (System.nanoTime() - start) / 1_000_000, (reset - start) / 1_000_000,
                    (loaded - reset) / 1_000_000, stages[0] / 1_000_000, stages[1] / 1_000_000,
                    stages[2] / 1_000_000, stages[3] / 1_000_000);
            MixWatch watching = watch;
            if (watching != null) {
                watching.onMixed(classes, resources, configs, mixed);
            }
            return new MixResult(mixed, argsShapes, generated, reading, answers);
        } finally {
            READ_IN_MIX.remove();
            MIXING.remove(span);
            SPANS.addLast(new Span(span.thread(), span.from(), System.currentTimeMillis()));
            while (SPANS.size() > SPAN_COUNT) {
                SPANS.pollFirst();
            }
            restoreProperties();
        }
    }

    private static void swapProperties() {
        synchronized (BOOTING) {
            if (swapped++ == 0) {
                gameService = System.getProperty(SERVICE);
                gameBootstrap = System.getProperty(BOOTSTRAP);
                System.setProperty(SERVICE, COPY + "CopyMixinService");
                System.setProperty(BOOTSTRAP, COPY + "CopyMixinBootstrap");
            }
        }
    }

    private static void restoreProperties() {
        synchronized (BOOTING) {
            if (--swapped == 0) {
                restoreProperty(SERVICE, gameService);
                restoreProperty(BOOTSTRAP, gameBootstrap);
            }
        }
    }

    public static boolean isMixingAt(String thread, long millis) {
        for (Span now : MIXING) {
            if (now.holds(thread, millis)) {
                return true;
            }
        }
        for (Span one : SPANS) {
            if (one.holds(thread, millis)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void close() {
        synchronized (BOOTING) {
            this.discard();
        }
    }

    private @Nullable Copy reset(Copy copy, boolean readAgain) {
        try {
            copy.reset().accept(readAgain);
            return copy;
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] Mixin's copy could not be reset for another mix, so a cold copy mixes instead: {}",
                    e.toString());
            closeLoader(copy.loader());
            return null;
        }
    }

    private void giveBack(Copy copy, int opened, int readings) {
        synchronized (BOOTING) {
            if (opened == this.generation && this.reusable.size() < MAX_REUSABLE) {
                this.reusable.add(copy);
                this.stale = readings != this.readings;
                return;
            }
        }
        closeLoader(copy.loader());
    }

    private Object[] mixIn(Copy copy, Set<String> targets, Set<String> whole, Map<String, byte[]> classes,
            Map<String, byte[]> resources, List<String> configs, BooleanSupplier stop) throws MixinCopyException {
        Decorations decorated = this.decorations;
        try {
            Map<String, byte[]> folded = new HashMap<>();
            classes.forEach((name, bytes) -> folded.put(name, decorated == null ? bytes : this.folding.fold(bytes)));
            return copy.mixer().apply(new Object[] {List.copyOf(targets), Map.copyOf(folded), Map.copyOf(resources),
                    List.copyOf(configs), this.sessionId, this.live, this.sharedPackages, this.more,
                    (BiConsumer<String, String>) MixinCopy::log, this.side, decorated.modIds(),
                    decorated.levels(), this.obfuscationContext, this.compatibility, stop, decorated.orders(),
                    this.livePlugins, this.liveMixins, (Function<String, @Nullable InputStream>) this::findLive,
                    this.extensions, this.running, Set.copyOf(whole),
                    Optional.ofNullable(this.loaderViews)});
        } catch (IllegalStateException e) {
            this.discard(copy);
            this.tellUnreadJar(e);
            throw new MixinCopyException(MixinFailures.describe(e), e);
        } catch (RuntimeException | LinkageError | ServiceConfigurationError e) {
            this.discard(copy);
            throw new MixinCopyException("Mixin's copy failed: " + e, e);
        }
    }

    private void tellUnreadJar(IllegalStateException failure) {
        Throwable zip = failure;
        while (zip != null && !(zip instanceof ZipException)) {
            zip = zip.getCause();
        }
        Matcher named = UNREAD_CONFIG.matcher(String.valueOf(failure.getMessage()));
        URL found = zip == null || !named.find() ? null : this.live.getResource(named.group(1));
        if (found == null || !found.getProtocol().equals("jar")) {
            return;
        }
        String config = named.group(1);
        try {
            String file = found.getPath();
            Path jar = Path.of(URI.create(file.substring(0, file.indexOf("!/"))));
            long written = (Files.getLastModifiedTime(jar).toMillis()
                    - ManagementFactory.getRuntimeMXBean().getStartTime()) / 1000;
            long fresh = -1;
            try (ZipFile read = new ZipFile(jar.toFile())) {
                ZipEntry entry = read.getEntry(config);
                if (entry != null) {
                    try (InputStream in = read.getInputStream(entry)) {
                        fresh = in.readAllBytes().length;
                    }
                }
            } catch (IOException e) {
            }
            LOGGER.info("[Hotwire] the mixin config {} could not be read from {}, written {} s after the game"
                    + " started; read afresh it gives {} bytes", config, jar.getFileName(), written, fresh);
        } catch (IOException | RuntimeException e) {
            LOGGER.info("[Hotwire] the jar of the mixin config {} could not be looked at: {}", config, e.toString());
        }
    }

    private @Nullable InputStream findLive(String name) {
        if (!name.equals(DEFAULT_REFMAP)) {
            return this.live.getResourceAsStream(name);
        }
        int paths = this.paths.get();
        DefaultRefmap known = this.defaultRefmap;
        if (known == null || known.paths() != paths) {
            try (InputStream in = this.live.getResourceAsStream(name)) {
                known = new DefaultRefmap(paths, in == null ? null : in.readAllBytes());
            } catch (IOException e) {
                return this.live.getResourceAsStream(name);
            }
            this.defaultRefmap = known;
        }
        byte[] bytes = known.bytes();
        return bytes == null ? null : new ByteArrayInputStream(bytes);
    }

    private void discard() {
        this.generation++;
        this.reusable.forEach(copy -> closeLoader(copy.loader()));
        this.reusable.clear();
    }

    private void discard(Copy copy) {
        closeLoader(copy.loader());
    }

    private static void closeLoader(URLClassLoader loader) {
        try {
            loader.close();
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] Mixin's copy could not be closed: {}", e.getMessage());
        }
    }

    static void log(String level, String message) {
        if (message.startsWith(REFUSED_PREFIX)) {
            String refused = message.substring(REFUSED_PREFIX.length());
            REFUSED_CONFIG.set(refused);
            REFUSED.put(refused.substring(0, Math.max(0, refused.indexOf(':'))), refused);
        }
        Matcher skipped = SKIPPED_MIXIN.matcher(message);
        if (skipped.find()) {
            SKIPPED.add(skipped.group(2).replace('.', '/') + " <- " + skipped.group(1));
        }
        Matcher redirected = REDIRECTED.matcher(message);
        if (redirected.find()) {
            REDIRECTED_BY.put(redirected.group(1), redirected.group(2));
        }

        if (message.startsWith("Error loading class")) {
            LOGGER.debug("[Hotwire] Mixin's copy, {}: {}", level, message);
            return;
        }
        LOGGER.info("[Hotwire] Mixin's copy, {}: {}", level, message);
    }

    public static @Nullable String findRedirectedBy(String failure) {
        for (Map.Entry<String, String> one : REDIRECTED_BY.entrySet()) {
            if (failure.contains(" in " + one.getKey() + " ")) {
                return one.getValue();
            }
        }
        return null;
    }

    public static @Nullable String findRefused(Collection<String> configs) {
        return configs.stream().map(REFUSED::get).filter(Objects::nonNull).findFirst().orElse(null);
    }

    public static boolean isSkippedByMixin(String type, String mixin) {
        String target = type + " <- ";
        return SKIPPED.stream().anyMatch(one -> one.startsWith(target)
                && mixin.endsWith("." + one.substring(target.length())));
    }

    private Copy open() throws MixinCopyException {
        List<URL> path = new ArrayList<>();
        path.add(toUrl(copyJar()));
        this.mixinJars.forEach(jar -> path.add(toUrl(jar)));
        return start(new CopyLoader(path.toArray(URL[]::new), MixinCopy.class.getClassLoader(),
                namesLauncher(this.mixinJars)));
    }

    private static Copy start(URLClassLoader loader) throws MixinCopyException {
        try {
            @SuppressWarnings("unchecked")
            Function<Object[], Object[]> mixer = load(loader, "CopyMixer", Function.class);
            @SuppressWarnings("unchecked")
            Consumer<Boolean> reset = load(loader, "CopyMixinReset", Consumer.class);
            return new Copy(loader, mixer, reset);
        } catch (MixinCopyException e) {
            closeLoader(loader);
            throw e;
        }
    }

    private static volatile @Nullable Boolean launcherNamed;
    public static final String KILT = "kilt";

    public static final String EXACT = "=";

    private static boolean namesLauncher(List<Path> jars) {
        Boolean known = launcherNamed;
        if (known != null) {
            return known;
        }

        if (FabricLoader.getInstance().isModLoaded(KILT)) {
            launcherNamed = true;
            LOGGER.info("[Hotwire] Kilt rewrites Mixin as it loads: Mixin's copy finds the loader's own classes in"
                    + " the game");
            return true;
        }
        byte[] wanted = "net/fabricmc/loader/impl".getBytes(StandardCharsets.UTF_8);
        boolean found = false;
        for (Path jar : jars) {
            try {
                byte[] info = readMixinInfo(jar);
                found |= info != null && contains(info, wanted);
            } catch (IOException e) {
            }
        }
        launcherNamed = found;
        if (found) {
            LOGGER.info("[Hotwire] the game's Mixin names Fabric Loader's launcher (Kilt's build): Mixin's copy finds"
                    + " the loader's own classes in the game");
        }
        return found;
    }

    static byte @Nullable [] readMixinInfo(Path jar) throws IOException {
        String name = "org/spongepowered/asm/mixin/transformer/MixinInfo.class";
        if (!jar.getFileSystem().equals(FileSystems.getDefault())) {
            try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(jar))) {
                for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    if (entry.getName().equals(name)) {
                        return zip.readAllBytes();
                    }
                }
            }
            return null;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry info = zip.getEntry(name);
            if (info == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(info)) {
                return in.readAllBytes();
            }
        }
    }

    private static boolean contains(byte[] bytes, byte[] part) {
        outer:
        for (int at = 0; at <= bytes.length - part.length; at++) {
            for (int one = 0; one < part.length; one++) {
                if (bytes[at + one] != part[one]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    static final class CopyLoader extends URLClassLoader {
        private final ClassLoader game;
        private final boolean launcher;

        CopyLoader(URL[] path, ClassLoader game, boolean launcher) {
            super(path, ClassLoader.getPlatformClassLoader());
            this.game = game;
            this.launcher = launcher;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (this.launcher && name.startsWith("org.objectweb.asm.")) {
                try {
                    return this.game.loadClass(name);
                } catch (ClassNotFoundException missing) {
                    return super.findClass(name);
                }
            }
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException missing) {
                if (this.launcher && (name.startsWith("net.fabricmc.loader.")
                        || name.startsWith("net.lenni0451.classtransform."))) {
                    return this.game.loadClass(name);
                }

                if (name.equals("dev.moon.hotwire.update.LiveNames")) {
                    return this.game.loadClass(name);
                }
                throw missing;
            }
        }
    }

    private static <T> T load(ClassLoader copy, String name, Class<T> as) throws MixinCopyException {
        try {
            return as.cast(copy.loadClass(COPY + name).getDeclaredConstructor().newInstance());
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            throw new MixinCopyException("Mixin's copy could not be loaded: " + e, e);
        }
    }

    private static synchronized Path copyJar() throws MixinCopyException {
        Path jar = copyJar;

        if (jar != null && Files.isRegularFile(jar)) {
            return jar;
        }
        try (InputStream in = MixinCopy.class.getResourceAsStream("mixin-copy.jar")) {
            if (in == null) {
                throw new MixinCopyException("Hotwire's jar has no mixin-copy.jar", null);
            }
            jar = MixinCopyJar.write(in.readAllBytes());
        } catch (IOException e) {
            throw new MixinCopyException("mixin-copy.jar could not be written out: " + e.getMessage(), e);
        }
        copyJar = jar;
        return jar;
    }

    private static void restoreProperty(String key, @Nullable String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static URL toUrl(Path path) {
        try {
            return path.toUri().toURL();
        } catch (MalformedURLException e) {
            throw new UncheckedIOException(new IOException(path + " is not a file", e));
        }
    }
}
