package dev.moon.hotwire.redefine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.Refmap;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.mixin_copy.ConfigTrim;
import dev.moon.hotwire.mixin_copy.MixinClassInfo;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class MixedCache {
    private static final Logger LOGGER = LoggerFactory.getLogger(MixedCache.class);
    private static final String LIVE = "LivePluginShape";
    private static final String PLUGIN = "\"plugin\"";
    private static final long FLUSH_MILLIS = 2000;

    private static final class ReadHash {
        private final WeakReference<byte[]> bytes;
        private final long hash;

        ReadHash(byte[] bytes, long hash) {
            this.bytes = new WeakReference<>(bytes);
            this.hash = hash;
        }
    }

    record AimedMixin(int config, int place, String mixin, Set<String> aims) {
    }

    private static final Comparator<AimedMixin> AIMED_ORDER = Comparator.comparingInt(AimedMixin::config)
            .thenComparingInt(AimedMixin::place);

    record Config(String name, CacheKey settings, Set<String> mixins, boolean plugin, Refmap refmap) {
    }

    record Aims(long hash, Set<String> targets) {
    }

    private final CacheStore store;

    private final ClassPacks packs;
    final MixinCopy copy;
    final CachedMixes.PluginAnswers answers;
    private final AtomicBoolean flushQueued = new AtomicBoolean();

    private final Set<String> uncached = ConcurrentHashMap.newKeySet();

    private final Map<String, Boolean> afresh = new ConcurrentHashMap<>();
    private volatile int afreshPaths = -1;

    private final Map<String, Aims> aims = new ConcurrentHashMap<>();
    private volatile int readsAt;
    private final Map<CacheKey, Config> parsed = new ConcurrentHashMap<>();
    private final Map<String, ReadHash> hashes = new ConcurrentHashMap<>();
    private final Set<CacheKey> holding = ConcurrentHashMap.newKeySet();

    private final Set<CacheKey> changed = ConcurrentHashMap.newKeySet();

    final Set<String> listed = ConcurrentHashMap.newKeySet();

    private final AtomicLong classesSaved = new AtomicLong();
    private final AtomicLong classesBefore = new AtomicLong();
    private final AtomicLong readsSaved = new AtomicLong();

    private final Set<CacheKey> counted = ConcurrentHashMap.newKeySet();

    private final Map<CacheKey, Unwritten> unwritten = new ConcurrentHashMap<>();

    private final Map<byte[], CacheKey> handedShapes = Collections.synchronizedMap(new WeakHashMap<>());
    @SuppressWarnings("ThreadPriorityCheck")
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("hotwire-cache").daemon().priority(Thread.MIN_PRIORITY).factory());

    MixedCache(CacheStore store, MixinCopy copy, CachedMixes.PluginAnswers answers) {
        this.store = store;
        this.copy = copy;
        this.answers = answers;
        this.packs = new ClassPacks(store);
    }

    private static final String KEYS = "mixed class 14";

    private static final @Nullable String KEY_DUMP = Flags.CACHE_KEY_DUMP;
    private final AtomicLong missedNoEntry = new AtomicLong();
    private final AtomicLong missedReads = new AtomicLong();
    private final AtomicLong missedPack = new AtomicLong();

    private static synchronized void dumpKey(String line) {
        try {
            Files.writeString(Path.of(Objects.requireNonNull(KEY_DUMP)), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the key dump could not be written: {}", e.toString());
        }
    }

    void learn(Map<String, Boolean> answers) {
        if (answers.isEmpty()) {
            return;
        }
        synchronized (this.afresh) {
            int paths = this.copy.findClassPathChanges();
            if (paths != this.afreshPaths) {
                this.afresh.clear();
                this.afreshPaths = paths;
            }
            this.afresh.putAll(answers);
        }
    }

    Map<String, CacheKey> findKeys(Set<String> targets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configNames) {
        return this.findKeys(targets, classes, resources, configNames, targets);
    }

    Map<String, CacheKey> findKeys(Set<String> targets, Map<String, byte[]> classes, Map<String, byte[]> resources,
            List<String> configNames, Set<String> wanted) {
        List<Config> configs = new ArrayList<>();
        for (String name : configNames) {
            byte[] json = resources.get(name);

            if (json == null) {
                if (this.uncached.add(name)) {
                    LOGGER.info("[Hotwire] the switch cache cannot read {}: classes it patches are mixed afresh", name);
                }
                return Map.of();
            }
            configs.add(this.readConfig(name, json, resources));
        }
        Map<String, List<AimedMixin>> byAim = this.indexAims(configs);
        if (byAim == null) {
            return Map.of();
        }

        CacheKey recipe = CacheKey.of("recipe 1").add(this.copy.getRecipe())
                .add(resources.getOrDefault(ConfigTrim.STARTS, new byte[0])).build();
        Map<String, CacheKey> keys = new LinkedHashMap<>();
        for (String target : targets) {
            if (!wanted.contains(target)) {
                continue;
            }
            byte[] original = classes.get(target);
            StringBuilder trace = KEY_DUMP == null ? null : new StringBuilder();
            Set<String> above = original == null ? Set.of() : this.findAbove(original, classes);
            Set<String> mixedAbove = new TreeSet<>(above);
            mixedAbove.removeIf(type -> classes.containsKey(type) && !targets.contains(type));
            CacheKey key = original == null ? null : this.findKey(recipe, target, original, configs, byAim,
                    this.findHandedAbove(above, targets, classes), above, mixedAbove, trace);
            if (key != null) {
                keys.put(target, key);
            }
            if (trace != null && key != null) {
                dumpKey(target + " " + Long.toHexString(key.high()) + " batch=" + targets.size() + trace + "\n");
            }
        }
        return keys;
    }

    void drop(CacheKey key) {
        this.unwritten.remove(key);
        this.store.remove(key);
    }

    MixinCopy.@Nullable MixResult find(CacheKey key, String target, byte[] original) {
        Unwritten waiting = this.unwritten.get(key);
        if (waiting != null && this.isHoldingStill(waiting.reads())) {
            byte[] mixed = Objects.requireNonNull(waiting.made().classes().get(target));
            return new MixinCopy.MixResult(Map.of(target, mixed), findShapesUsed(mixed, waiting.made()),
                    findGeneratedFor(target, waiting.made()), Set.of());
        }
        byte[] listed = this.store.get(key, null);
        if (listed == null) {
            this.missedNoEntry.incrementAndGet();
            return null;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(listed))) {
            CacheKey reads = new CacheKey(in.readLong(), in.readLong());
            if (!this.isHolding(reads)) {
                this.missedReads.incrementAndGet();
                return null;
            }
            List<CacheKey> used = new ArrayList<>();
            used.add(key);
            CacheKey body = new CacheKey(in.readLong(), in.readLong());
            byte[] mixed = this.packs.get(body, original, used);
            if (mixed == null) {
                this.missedPack.incrementAndGet();
                return null;
            }
            this.count(used, key, original.length);
            Map<String, String> argsShapes = new LinkedHashMap<>();
            for (int count = in.readInt(); count > 0; count--) {
                argsShapes.put(in.readUTF(), in.readUTF());
            }
            Map<String, byte[]> generated = new LinkedHashMap<>();
            for (int count = in.readInt(); count > 0; count--) {
                String name = in.readUTF();
                byte[] bytes = this.store.get(findPartKey(key, name), null);
                if (bytes == null) {
                    return null;
                }
                generated.put(name, bytes);
            }
            return new MixinCopy.MixResult(Map.of(target, mixed), argsShapes, generated, Set.of());
        } catch (IOException e) {
            return null;
        }
    }

    private void count(List<CacheKey> keys, CacheKey entry, int before) {
        boolean first = !this.counted.contains(entry);
        long bytes = 0;
        for (CacheKey one : keys) {
            if (this.counted.add(one)) {
                bytes += this.store.findSize(one);
            }
        }
        this.classesSaved.addAndGet(bytes);
        if (first) {
            this.classesBefore.addAndGet(before);
        }
    }

    private boolean isHolding(CacheKey reads) {
        int changes = this.copy.findReadChanges();
        if (changes != this.readsAt) {
            this.holding.clear();
            this.changed.clear();
            this.readsAt = changes;
        }
        if (this.holding.contains(reads)) {
            return true;
        }
        if (this.changed.contains(reads)) {
            return false;
        }
        byte[] list = this.store.get(reads, null);
        if (list == null) {
            return false;
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(list))) {
            for (int count = in.readInt(); count > 0; count--) {
                String name = in.readUTF();
                byte[] now = this.copy.findReadable(name);
                long saved = in.readLong();
                if (this.hashOf(name, now) != saved) {
                    LOGGER.info("[Hotwire] the switch cache's saved read of {} no longer holds: saved {}, now {} of "
                            + "{} bytes", name, Long.toHexString(saved), Long.toHexString(this.hashOf(name, now)),
                            now == null ? -1 : now.length);
                    this.changed.add(reads);
                    return false;
                }
            }
        } catch (IOException e) {
            return false;
        }

        if (this.copy.findReadChanges() == changes) {
            this.holding.add(reads);
        }
        return true;
    }

    private record Unwritten(MixinCopy.MixResult made, UnwrittenReads reads) {
    }

    private static final class UnwrittenReads {
        private final Map<String, byte @Nullable []> read;
        private int checkedAt = -1;
        private boolean holds;

        UnwrittenReads(Map<String, byte @Nullable []> read) {
            this.read = read;
        }
    }

    private boolean isHoldingStill(UnwrittenReads reads) {
        synchronized (reads) {
            int changes = this.copy.findReadChanges();
            if (reads.checkedAt != changes) {
                reads.holds = true;
                for (Map.Entry<String, byte @Nullable []> one : reads.read.entrySet()) {
                    String name = one.getKey();
                    reads.holds &= this.hashOf(name, one.getValue()) == this.hashOf(name, this.copy.findReadable(name));
                }
                reads.checkedAt = changes;
            }
            return reads.holds;
        }
    }

    void save(Map<String, CacheKey> keys, MixinCopy.MixResult made, Map<String, byte[]> classes, boolean stopped) {
        int changes = this.copy.findReadChanges();
        Map<String, byte @Nullable []> readNow = stopped ? Map.of() : this.findRead(made);
        Map<String, byte[]> originals = new HashMap<>(classes);
        if (!stopped) {
            UnwrittenReads unwrittenReads = new UnwrittenReads(readNow);
            keys.forEach((target, key) -> {
                if (made.classes().containsKey(target)) {
                    this.unwritten.put(key, new Unwritten(made, unwrittenReads));
                }
            });
        }
        this.writer.execute(() -> {
            try {
                Map<String, byte @Nullable []> read = stopped ? this.findRead(made) : readNow;
                if (stopped && this.copy.findReadChanges() != changes) {
                    return;
                }
                CacheKey reads = this.saveReads(read, changes);
                if (reads == null) {
                    return;
                }
                keys.forEach((target, key) -> {
                    byte[] mixed = made.classes().get(target);
                    if (mixed != null) {
                        this.write(key, reads, target, mixed, made, originals);
                    }
                });
            } finally {
                keys.values().forEach(this.unwritten::remove);
            }
        });
        if (this.flushQueued.compareAndSet(false, true)) {
            this.writer.execute(() -> {
                try {
                    Thread.sleep(FLUSH_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                this.flushQueued.set(false);
                this.store.flush();
            });
        }
    }

    private Map<String, byte @Nullable []> findRead(MixinCopy.MixResult made) {
        Map<String, byte @Nullable []> read = new TreeMap<>(this.copy.findReadBytes(made.read()));
        read.keySet().removeIf(this.listed::contains);
        return read;
    }

    private @Nullable CacheKey saveReads(Map<String, byte @Nullable []> read, int changes) {
        ByteArrayOutputStream list = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(list)) {
            out.writeInt(read.size());
            for (Map.Entry<String, byte @Nullable []> one : new TreeMap<>(read).entrySet()) {
                out.writeUTF(one.getKey());
                out.writeLong(this.hashOf(one.getKey(), one.getValue()));
            }
        } catch (IOException e) {
            return null;
        }
        byte[] bytes = list.toByteArray();
        CacheKey reads = CacheKey.of("reads 1").add(bytes).build();
        this.store.put(reads, bytes, null);
        if (this.counted.add(reads)) {
            this.readsSaved.addAndGet(this.store.findSize(reads));
        }
        if (this.copy.findReadChanges() == changes) {
            this.holding.add(reads);
        }
        return reads;
    }

    static Map<String, String> findShapesUsed(byte[] mixed, MixinCopy.MixResult made) {
        Map<String, String> shapes = new TreeMap<>(made.argsShapes());
        shapes.keySet().removeIf(name -> !ClassBytes.mentions(mixed, name));
        return shapes;
    }

    private static Map<String, byte[]> findGeneratedFor(String target, MixinCopy.MixResult made) {
        Map<String, byte[]> generated = new TreeMap<>(made.generated());
        generated.keySet().removeIf(name -> !name.startsWith(target + "$"));
        return generated;
    }

    private void write(CacheKey key, CacheKey reads, String target, byte[] mixed, MixinCopy.MixResult made,
            Map<String, byte[]> originals) {
        ByteArrayOutputStream listed = new ByteArrayOutputStream();
        List<CacheKey> used = new ArrayList<>();
        try (DataOutputStream out = new DataOutputStream(listed)) {
            out.writeLong(reads.high());
            out.writeLong(reads.low());
            CacheKey body = this.packs.put(target, mixed, originals.get(target), used);
            out.writeLong(body.high());
            out.writeLong(body.low());
            Map<String, String> shapes = findShapesUsed(mixed, made);
            out.writeInt(shapes.size());
            for (Map.Entry<String, String> shape : shapes.entrySet()) {
                out.writeUTF(shape.getKey());
                out.writeUTF(shape.getValue());
            }
            Map<String, byte[]> generated = findGeneratedFor(target, made);
            out.writeInt(generated.size());
            for (Map.Entry<String, byte[]> one : generated.entrySet()) {
                out.writeUTF(one.getKey());
                this.replace(findPartKey(key, one.getKey()), one.getValue());
            }
        } catch (IOException e) {
            return;
        }

        this.replace(key, listed.toByteArray());
        used.add(key);
        byte[] original = originals.get(target);
        this.count(used, key, original == null ? mixed.length : original.length);
    }

    private void replace(CacheKey key, byte[] value) {
        this.store.remove(key);
        this.store.put(key, value, null);
    }

    CachedMixes.Sizes findSaved() {
        return new CachedMixes.Sizes(this.classesSaved.get(), this.classesBefore.get(), this.readsSaved.get());
    }

    String describe() {
        return this.store.describe() + ", missed by no entry " + this.missedNoEntry + ", by reads " + this.missedReads
                + ", by pack " + this.missedPack;
    }

    CacheStore getStore() {
        return this.store;
    }

    long findFilled(CacheKey plan) {
        byte[] mark = this.store.get(this.findFilledKey(plan), null);
        return mark == null ? -1 : ByteBuffer.wrap(mark).getLong();
    }

    void markFilled(CacheKey plan, CacheKey mods, long bytes) {
        this.writer.execute(() -> {
            this.store.put(this.findFilledKey(plan), ByteBuffer.allocate(Long.BYTES).putLong(bytes).array(), null);
            this.store.put(findModsKey(mods), new byte[] {1}, null);
            this.store.flush();
        });
    }

    void markStep(CacheKey step) {
        this.writer.execute(() -> this.store.put(this.findFilledKey(step), ByteBuffer.allocate(Long.BYTES).putLong(0)
                .array(), null));
    }

    void markAudited(CacheKey step) {
        this.writer.execute(() -> this.store.put(findAuditedKey(this.findFilledKey(step)), new byte[] {1}, null));
    }

    boolean isAudited(CacheKey step) {
        return this.store.get(findAuditedKey(this.findFilledKey(step)), null) != null;
    }

    private static CacheKey findAuditedKey(CacheKey filled) {
        return CacheKey.of("audited 1").add(filled.high()).add(filled.low()).build();
    }

    boolean hasBeenFilled(CacheKey mods) {
        return this.store.get(findModsKey(mods), null) != null;
    }

    private static CacheKey findModsKey(CacheKey mods) {
        return CacheKey.of("filled mods 1").add(mods.high()).add(mods.low()).build();
    }

    private CacheKey findFilledKey(CacheKey plan) {
        return CacheKey.of("filled 2").add(KEYS).add(this.copy.getRecipe()).add(plan.high()).add(plan.low()).build();
    }

    void clear() {
        this.writer.execute(() -> {
            this.store.clear();
            this.holding.clear();
            this.changed.clear();
            this.counted.clear();
            this.classesSaved.set(0);
            this.classesBefore.set(0);
            this.readsSaved.set(0);
        });
    }

    long getBytes() {
        return this.store.getBytes();
    }

    long hashOfMixin(String mixin) {
        long hash = 0;
        for (String type = mixin; type != null && !type.startsWith("java/"); ) {
            byte[] bytes = this.copy.findReadable(type);
            if (bytes == null) {
                break;
            }
            hash = hash * 31 + this.hashOf(type, bytes);
            type = ClassHeader.of(bytes).superName();
        }
        return hash;
    }

    @SuppressWarnings("ReferenceEquality")
    long hashOf(String name, byte @Nullable [] bytes) {
        if (bytes == null) {
            return 0;
        }
        ReadHash known = this.hashes.get(name);
        if (known != null && known.bytes.get() == bytes) {
            return known.hash;
        }
        CacheKey key = CacheKey.of("read").add(bytes).build();
        long hash = key.high() ^ key.low();
        this.hashes.put(name, new ReadHash(bytes, hash));
        return hash;
    }

    private static CacheKey findPartKey(CacheKey key, String name) {
        return CacheKey.of("mixed part 1").add(key.high()).add(key.low()).add(name).build();
    }

    CacheKey findHandedAbove(Set<String> above, Set<String> targets, Map<String, byte[]> classes) {
        CacheKey.Builder handed = CacheKey.of("handed above 1");
        for (String type : above) {
            byte[] bytes = classes.get(type);
            if (bytes != null && !targets.contains(type)) {
                CacheKey shape = this.findShape(bytes);
                handed.add(type).add(shape.high()).add(shape.low());
            }
        }
        return handed.build();
    }

    CacheKey findShape(byte[] bytes) {
        CacheKey known = this.handedShapes.get(bytes);
        if (known != null) {
            return known;
        }
        ClassHeader header = ClassHeader.of(bytes);
        CacheKey.Builder shape = CacheKey.of("shape 2").add(String.valueOf(header.superName()))
                .add(header.access());
        new TreeSet<>(header.interfaces()).forEach(shape::add);
        List<String> members = new ArrayList<>();
        header.fields().forEach(field -> members.add("f " + GeneratedNames.mask(field.name()) + field.desc()
                + " " + field.access()));
        header.methods().forEach(method -> members.add("m " + GeneratedNames.mask(method.name()) + method.desc()
                + " " + method.access()));
        members.sort(null);
        members.forEach(shape::add);
        CacheKey made = shape.build();
        this.handedShapes.put(bytes, made);
        return made;
    }

    Set<String> findAbove(byte[] original, Map<String, byte[]> classes) {
        Set<String> found = new TreeSet<>();
        Set<String> seen = new HashSet<>();
        List<byte[]> next = new ArrayList<>(List.of(original));
        while (!next.isEmpty()) {
            for (String type : ClassHeader.of(next.removeLast()).findAbove()) {
                if (!seen.add(type) || type.startsWith("java/")) {
                    continue;
                }
                byte[] bytes = classes.get(type);
                if (bytes == null) {
                    bytes = this.copy.findReadable(type);
                }
                found.add(type);
                if (bytes != null) {
                    next.add(bytes);
                }
            }
        }
        return found;
    }

    @Nullable CacheKey findKey(CacheKey recipe, String target, byte[] original, List<MixedCache.Config> configs,
            Map<String, List<MixedCache.AimedMixin>> byAim, CacheKey others, Set<String> above, Set<String> mixedAbove,
            @Nullable StringBuilder trace) {
        CacheKey.Builder key = CacheKey.of(MixedCache.KEYS).add(recipe.high()).add(recipe.low()).add(target).add(original)
                .add(others.high()).add(others.low());
        if (trace != null) {
            trace.append(" handed=").append(Long.toHexString(others.high())).append(" above=").append(mixedAbove);
        }
        List<String> types = new ArrayList<>();
        types.add(target);
        types.addAll(mixedAbove);

        TreeSet<MixedCache.AimedMixin> relevant = new TreeSet<>(MixedCache.AIMED_ORDER);
        relevant.addAll(byAim.getOrDefault(target, List.of()));
        above.forEach(type -> relevant.addAll(byAim.getOrDefault(type, List.of())));
        Map<Integer, List<MixedCache.AimedMixin>> byConfig = new TreeMap<>();
        relevant.forEach(one -> byConfig.computeIfAbsent(one.config(), any -> new ArrayList<>()).add(one));
        for (Map.Entry<Integer, List<MixedCache.AimedMixin>> each : byConfig.entrySet()) {
            MixedCache.Config config = configs.get(each.getKey());
            List<String> aiming = new ArrayList<>();
            for (MixedCache.AimedMixin one : each.getValue()) {
                key.add(one.mixin()).add(this.hashOfMixin(one.mixin()));
                for (String type : types) {
                    if (one.aims().contains(type)) {
                        aiming.add(type + " " + one.mixin());
                    }
                }
            }
            if (aiming.isEmpty()) {
                continue;
            }
            key.add(config.settings().high()).add(config.settings().low()).add(this.copy.findDecoration(
                    config.name()));
            if (trace != null) {
                trace.append(" | ").append(config.name()).append(' ').append(Long.toHexString(config.settings().high()))
                        .append(' ').append(aiming.size());
            }
            for (String aimed : aiming) {
                key.add(aimed);
                if (config.plugin()) {
                    int space = aimed.indexOf(' ');
                    Boolean answer = this.answers.ask(config.name(), aimed.substring(0, space).replace('/', '.'),
                            aimed.substring(space + 1).replace('/', '.'));
                    if (answer == null && this.afreshPaths == this.copy.findClassPathChanges()) {
                        answer = this.afresh.get(aimed.replace('/', '.'));
                    }
                    if (answer == null) {
                        if (this.uncached.add(config.name())) {
                            LOGGER.info("[Hotwire] classes {} patches are mixed afresh each time: the game holds no"
                                    + " plugin of it to ask", config.name());
                        }
                        return null;
                    }
                    key.add(answer ? 1 : 0);
                    if (trace != null && !answer) {
                        trace.append(" no:").append(aimed.substring(aimed.indexOf(' ') + 1));
                    }
                }
            }
        }
        return key.build();
    }

    @Nullable Map<String, List<MixedCache.AimedMixin>> indexAims(List<MixedCache.Config> configs) {
        Map<String, List<MixedCache.AimedMixin>> byAim = new HashMap<>();
        for (int at = 0; at < configs.size(); at++) {
            int place = 0;
            for (String mixin : configs.get(at).mixins()) {
                Set<String> aims = this.findAims(mixin, configs.get(at));
                if (aims == null) {
                    return null;
                }
                MixedCache.AimedMixin one = new MixedCache.AimedMixin(at, place++, mixin, aims);
                aims.forEach(aim -> byAim.computeIfAbsent(aim, any -> new ArrayList<>()).add(one));
            }
        }
        return byAim;
    }

    MixedCache.Config readConfig(String name, byte[] json, Map<String, byte[]> resources) {
        String refmapName = ConfigTrim.readRefmapOf(json);
        byte[] refmap = refmapName == null ? null : resources.get(refmapName);
        CacheKey bytes = CacheKey.of("config bytes 1").add(name).add(json)
                .add(refmap == null ? new byte[0] : refmap).build();
        return this.parsed.computeIfAbsent(bytes, any -> {
            String text = new String(json, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
            root.remove("mixins");
            root.remove("client");
            root.remove("server");
            Set<String> mixins = new TreeSet<>();
            for (String listed : ConfigTrim.readListed(json, this.copy.getSide())) {
                mixins.add(listed.replace('.', '/'));
            }
            this.listed.addAll(mixins);
            ConfigTrim.readUnlisted(json).forEach(unlisted -> mixins.add(unlisted.replace('.', '/')));
            CacheKey settings = CacheKey.of("config 1").add(name).add(root.toString())
                    .add(refmap == null ? new byte[0] : refmap).build();
            return new MixedCache.Config(name, settings, mixins, text.contains(MixedCache.LIVE)
                    || text.contains(MixedCache.PLUGIN), new Refmap(refmap));
        });
    }

    @Nullable Set<String> findAims(String mixin, MixedCache.Config config) {
        byte[] bytes = this.copy.findReadable(mixin);
        if (bytes == null) {
            return null;
        }
        long hash = this.hashOf(mixin, bytes) * 31 + config.settings().high();
        MixedCache.Aims known = this.aims.get(mixin);
        if (known != null && known.hash() == hash) {
            return known.targets();
        }
        Set<String> read = MixinClassInfo.read(bytes).getTargets(mixin, config.refmap());
        this.aims.put(mixin, new MixedCache.Aims(hash, read));
        return read;
    }
}
