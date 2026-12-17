package dev.moon.hotwire.redefine;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.StartTimes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SiteCache {
    private static final Logger LOGGER = LoggerFactory.getLogger(SiteCache.class);
    private static final String RECIPE = "call sites 5";

    private static volatile @Nullable SiteCache active;
    private static volatile @Nullable SiteCache opened;

    private static volatile @Nullable CacheStore last;

    private static volatile String lastSaid = "";
    private static final ThreadLocal<Boolean> UNSURE = new ThreadLocal<>();

    private final CacheStore store;
    private final CacheKey stamp;

    private final long code;
    private final Path distrust;

    private static final int NOTERS = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
    private static final int WAITING_MOST = 16;

    static volatile int checkOneIn = 64;
    private final List<Thread> noting = new CopyOnWriteArrayList<>();

    @SuppressWarnings("ThreadPriorityCheck")
    private final ThreadPoolExecutor notes = new ThreadPoolExecutor(NOTERS, NOTERS, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(WAITING_MOST), task -> {
                Thread thread = Thread.ofPlatform().daemon().name("hotwire-sites").priority(Thread.MIN_PRIORITY)
                        .unstarted(task);
                this.noting.add(thread);
                return thread;
            }, (task, pool) -> task.run());
    private final AtomicInteger given = new AtomicInteger();
    private final AtomicInteger byParents = new AtomicInteger();
    private final AtomicInteger restored = new AtomicInteger();
    private final AtomicInteger made = new AtomicInteger();
    private final AtomicInteger early = new AtomicInteger();
    private final AtomicInteger differing = new AtomicInteger();
    private final AtomicInteger notesDiffering = new AtomicInteger();

    private SiteCache(CacheStore store, CacheKey stamp, long code, Path distrust) {
        this.store = store;
        this.stamp = stamp;
        this.code = code;
        this.distrust = distrust;
    }

    public static void open(CacheStore store, CacheKey stamp, long code, Path distrust) {
        last = store;
        try {
            if (Files.isRegularFile(distrust) && Files.readString(distrust).equals(stamp.toString())) {
                LOGGER.info("[Hotwire] call sites are made as classes load: the store gave a class wrong with"
                        + " these jars");
                return;
            }
        } catch (IOException | RuntimeException e) {
            return;
        }
        opened = new SiteCache(store, stamp, code, distrust);
        active = opened;
    }

    static void markUnsure() {
        UNSURE.set(Boolean.TRUE);
    }

    static boolean takeUnsure() {
        boolean unsure = UNSURE.get() != null;
        UNSURE.remove();
        return unsure;
    }

    public static byte @Nullable [] rewrite(String internalName, byte[] bytes) {
        SiteInputs.writeMixed(internalName, bytes);
        SiteCache cache = active;
        if (cache == null || !ClassBytes.mentions(bytes, HandlerGuards.MERGED_BYTES)) {
            return HandlerGuards.rewrite(internalName, bytes);
        }

        try {
            return cache.find(internalName, bytes);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {} keeps its callbacks called direct: {}, at the root {}", internalName, e,
                    Causes.findInnermost(e).toString());
            return null;
        }
    }

    private byte @Nullable [] find(String internalName, byte[] bytes) {
        long began = System.nanoTime();
        MixedNames names = MixedNames.read(bytes);
        if (names == null) {
            return HandlerGuards.rewriteOrThrow(internalName, bytes, true);
        }
        long plain = names.findPlainHash();
        CacheKey key = CacheKey.of(RECIPE).add(this.stamp.high()).add(this.stamp.low()).add(internalName)
                .add(plain).build();
        long keyed = System.nanoTime();
        byte[] named = this.store.get(key, null);
        CacheKey sites = named == null || named.length != 2 * Long.BYTES ? null : readKey(named);
        CacheKey parents = null;
        CacheKey fromParents = null;
        if (sites == null) {
            parents = this.findParentsKey(internalName, plain);
            fromParents = this.findByParents(parents);
            sites = fromParents;
        }
        byte[] saved = sites == null ? null : this.store.get(sites, null);
        long read = System.nanoTime();
        Fit fit = saved == null ? null : fit(saved, names);
        StartTimes.add("call sites: tell the class from its last start", began, keyed);
        StartTimes.add("call sites: read the store", keyed, read);
        StartTimes.add("call sites: put this start's names in", read);
        if (fit != null) {
            this.given.incrementAndGet();
            if (fromParents != null) {
                this.byParents.incrementAndGet();
                this.store.put(key, writeKey(fromParents), null);
            }
            byte[] stored = this.store.get(findNotesKey(key), null);
            if (stored == null && fromParents != null && parents != null) {
                stored = this.store.get(findNotesKey(parents), null);
                if (stored != null) {
                    this.store.put(findNotesKey(key), stored, null);
                }
            }

            boolean checked = stored != null && (Flags.VERIFY_SITE_NOTES || this.isCheckedNow());
            if (stored != null && !checked && SiteNotes.restore(internalName, stored)) {
                this.restored.incrementAndGet();
            } else {
                this.note(internalName, bytes, fit.getBytes(), key, stored);
            }
            return fit.getBytes();
        }
        Map<String, Long> before = Overrides.beginReads();
        byte[] sited;
        Map<String, Long> reads;
        UNSURE.remove();
        try {
            sited = HandlerGuards.rewriteOrThrow(internalName, bytes, true);
        } finally {
            reads = Overrides.endReads(before);
        }
        if (takeUnsure()) {
            this.early.incrementAndGet();
            return sited;
        }

        long sitesHash = 0;
        if (sited != null) {
            MixedNames sitedNames = MixedNames.read(sited);
            sitesHash = sitedNames == null ? CacheKey.of("whole").add(sited).build().low() : sitedNames.findPlainHash();
        }
        CacheKey madeSites = CacheKey.of("call sites of 1").add(internalName).add(plain).add(sitesHash)
                .add(sited == null ? 0L : 1L).build();
        if (this.store.findSize(madeSites) == 0) {
            this.store.put(madeSites, pack(names, sited), null);
        }
        this.store.put(key, writeKey(madeSites), null);
        CacheKey madeFrom = parents == null ? this.findParentsKey(internalName, plain) : parents;
        this.putParents(madeFrom, madeSites, reads);

        byte[] noted = SiteNotes.capture(internalName);
        this.putOver(findNotesKey(key), noted);
        this.putOver(findNotesKey(madeFrom), noted);
        this.made.incrementAndGet();
        return sited;
    }

    private static CacheKey readKey(byte[] named) {
        ByteBuffer read = ByteBuffer.wrap(named);
        return new CacheKey(read.getLong(), read.getLong());
    }

    private static byte[] writeKey(CacheKey key) {
        return ByteBuffer.allocate(2 * Long.BYTES).putLong(key.high()).putLong(key.low()).array();
    }

    private static CacheKey findNotesKey(CacheKey key) {
        return CacheKey.of("call site notes 1").add(key.high()).add(key.low()).build();
    }

    private CacheKey findParentsKey(String internalName, long plain) {
        return CacheKey.of("call site parents 2").add(this.code).add(Runtime.version().toString()).add(internalName)
                .add(plain).build();
    }

    private @Nullable CacheKey findByParents(CacheKey parents) {
        byte[] stored = this.store.get(parents, null);
        if (stored == null) {
            return null;
        }
        try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(stored))) {
            CacheKey sites = new CacheKey(data.readLong(), data.readLong());
            for (int count = data.readInt(), at = 0; at < count; at++) {
                String name = data.readUTF();
                long was = data.readLong();

                if (name.startsWith(Overrides.MOD_OF)
                        ? !TripwireSites.isModStill(name.substring(Overrides.MOD_OF.length()), was)
                        : Overrides.readHash(name) != was) {
                    return null;
                }
            }
            return sites;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void putParents(CacheKey parents, CacheKey sites, Map<String, Long> reads) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 + reads.size() * 48);
        try (DataOutputStream data = new DataOutputStream(out)) {
            data.writeLong(sites.high());
            data.writeLong(sites.low());
            data.writeInt(reads.size());
            for (Map.Entry<String, Long> read : reads.entrySet()) {
                data.writeUTF(read.getKey());
                data.writeLong(read.getValue());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        this.store.remove(parents);
        this.store.put(parents, out.toByteArray(), null);
    }

    private void putOver(CacheKey key, byte[] value) {
        this.store.remove(key);
        this.store.put(key, value, null);
    }

    private boolean isCheckedNow() {
        int oneIn = checkOneIn;
        return oneIn > 0 && this.notes.getQueue().remainingCapacity() > 0
                && ThreadLocalRandom.current().nextInt(oneIn) == 0;
    }

    private void note(String internalName, byte[] bytes, byte @Nullable [] given, CacheKey key,
            byte @Nullable [] stored) {
        Runnable task = () -> {
            long began = System.nanoTime();
            try {
                UNSURE.remove();
                byte[] now = HandlerGuards.rewriteOrThrow(internalName, bytes, true);

                if (takeUnsure()) {
                    this.early.incrementAndGet();
                } else if (!Arrays.equals(now, given)) {
                    List<String> where = given == null || now == null ? List.of() : findDifferingMethods(given, now);
                    this.markDistrusted(internalName, "they are not the sites made now, in " + where.stream().map(
                            method -> internalName.replace('/', '.') + "." + method.substring(0, method.indexOf('(')))
                            .toList());
                } else {
                    byte[] noted = SiteNotes.capture(internalName);
                    if (stored == null) {
                        this.store.put(findNotesKey(key), noted, null);
                    } else if (!Arrays.equals(stored, noted)) {
                        this.notesDiffering.incrementAndGet();
                        LOGGER.warn("[Hotwire] {}'s notes from the store are not the notes made now: {}", internalName,
                                SiteNotes.findDifference(internalName, stored, noted));
                        this.putOver(findNotesKey(key), noted);
                    }
                }
            } catch (RuntimeException | LinkageError e) {
                this.markDistrusted(internalName, "making them now failed: " + e);
            }
            StartTimes.add("call sites: notes beside the start", began);
        };
        this.notes.execute(task);
    }

    static List<String> findDifferingMethods(byte[] one, byte[] other) {
        Map<String, byte[]> left = writeEachMethod(one);
        Map<String, byte[]> right = writeEachMethod(other);
        Set<String> names = new java.util.TreeSet<>(left.keySet());
        names.addAll(right.keySet());
        List<String> differing = new ArrayList<>();
        for (String name : names) {
            if (!Arrays.equals(left.get(name), right.get(name)) && differing.size() < 8) {
                differing.add(name);
            }
        }
        return differing;
    }

    private static Map<String, byte[]> writeEachMethod(byte[] bytes) {
        Map<String, byte[]> written = new HashMap<>();
        for (org.objectweb.asm.tree.MethodNode method : dev.moon.hotwire.classfile.ClassNodes.read(bytes, 0).methods) {
            org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(0);
            writer.visit(org.objectweb.asm.Opcodes.V21, org.objectweb.asm.Opcodes.ACC_PUBLIC, "M", null,
                    "java/lang/Object", null);
            method.accept(writer);
            written.put(method.name + method.desc, writer.toByteArray());
        }
        return written;
    }

    private void markDistrusted(String internalName, String why) {
        this.differing.incrementAndGet();
        if (active == this) {
            active = null;
        }
        LOGGER.warn("[Hotwire] {} was given call sites from the store and {}: the store is not asked again with"
                + " these jars", internalName, why);
        try {
            Files.writeString(this.distrust, this.stamp.toString());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the store of call sites could not be marked: {}", e.toString());
        }
    }

    static String findLastSaid() {
        return lastSaid;
    }

    public static void clear() {
        CacheStore store = last;
        if (store != null) {
            store.clear();
        }
    }

    @SuppressWarnings("ThreadPriorityCheck")
    public static void finish() {
        SiteCache cache = opened;
        if (cache == null) {
            Overrides.endStart();
            return;
        }
        opened = null;
        active = null;
        cache.notes.shutdown();

        cache.noting.forEach(thread -> thread.setPriority(Thread.NORM_PRIORITY));

        boolean interrupted = false;
        while (true) {
            try {
                if (cache.notes.awaitTermination(1, TimeUnit.MINUTES)) {
                    break;
                }
                LOGGER.warn("[Hotwire] the notes of the classes given their sites are still being made");
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        Overrides.endStart();
        lastSaid = "call sites: " + cache.given.get() + " classes given theirs (" + cache.byParents.get()
                + " by their parents, " + cache.restored.get() + " with their notes), " + cache.made.get() + " made, "
                + cache.early.get() + " before the mods were read, "
                + cache.differing.get() + " differing" + (Flags.VERIFY_SITE_NOTES ? ", "
                + cache.notesDiffering.get() + " with other notes" : "");
        StartTimes.mark(lastSaid);

        Thread.ofPlatform().daemon().name("hotwire-sites-flush").start(() -> {
            cache.store.flush();
            cache.store.release();
        });
    }

    static final class Fit {
        private final byte @Nullable [] bytes;

        private Fit(byte @Nullable [] bytes) {
            this.bytes = bytes;
        }

        byte @Nullable [] getBytes() {
            return this.bytes;
        }
    }

    static byte[] pack(MixedNames names, byte @Nullable [] sited) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(sited == null ? 256 : sited.length + 256);
        try (DataOutputStream data = new DataOutputStream(out)) {
            List<String> changing = names.getChanging();
            data.writeInt(changing.size());
            for (String name : changing) {
                data.writeShort(name.length());
                data.write(name.getBytes(StandardCharsets.ISO_8859_1));
            }
            data.writeBoolean(sited != null);
            if (sited != null) {
                data.write(sited);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    static @Nullable Fit fit(byte[] saved, MixedNames names) {
        try (DataInputStream data = new DataInputStream(new ByteArrayInputStream(saved))) {
            List<String> now = names.getChanging();
            if (data.readInt() != now.size()) {
                return null;
            }
            Map<String, String> renamed = new HashMap<>();
            for (String name : now) {
                String was = new String(data.readNBytes(data.readUnsignedShort()), StandardCharsets.ISO_8859_1);
                String other = renamed.put(was, name);
                if (other != null && !other.equals(name)) {
                    return null;
                }
            }
            if (!data.readBoolean()) {
                return new Fit(null);
            }
            MixedNames sited = MixedNames.read(data.readAllBytes());
            if (sited == null) {
                return null;
            }
            renamed.entrySet().removeIf(name -> name.getKey().equals(name.getValue()));

            List<String> longestFirst = new ArrayList<>(renamed.keySet());
            longestFirst.sort(Comparator.comparingInt(String::length).reversed());

            Set<String> own = new HashSet<>(names.getNames());
            return new Fit(sited.rename(name -> {
                String whole = renamed.get(name);
                return whole != null ? whole : own.contains(name) || (name.indexOf('$') < 0 && name.indexOf('-') < 0)
                        ? name : rename(name, longestFirst, renamed);
            }));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String rename(String name, List<String> longestFirst, Map<String, String> renamed) {
        StringBuilder out = null;
        int from = 0;
        for (int at = 0; at < name.length(); at++) {
            for (String was : longestFirst) {
                if (name.startsWith(was, at)) {
                    out = out == null ? new StringBuilder(name.length() + 8) : out;
                    out.append(name, from, at).append(renamed.get(was));
                    at += was.length() - 1;
                    from = at + 1;
                    break;
                }
            }
        }
        return out == null ? name : out.append(name, from, name.length()).toString();
    }
}
