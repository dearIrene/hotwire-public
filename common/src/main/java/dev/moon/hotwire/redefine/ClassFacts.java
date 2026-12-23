package dev.moon.hotwire.redefine;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.cache.CacheStore;
import dev.moon.hotwire.cache.CodeRecipe;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.jvm.ClassPathIndex;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ClassFacts {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClassFacts.class);
    private static final int NAMED = 5;

    private static final int PARTS = 8;
    public static final long CAP = 16L << 20;

    private final LoadedClassBytes defined;
    private final Function<Class<?>, @Nullable Path> codeJar;
    private final Predicate<String> readAsFiled;
    private final Supplier<CacheStore> opener;

    private final @Nullable BiFunction<String, Predicate<String>, byte @Nullable []> recipes;
    private volatile @Nullable CacheStore store;
    private final List<Kind<?>> kinds = new CopyOnWriteArrayList<>();

    private final Map<Path, Optional<ZipFile>> listings = new ConcurrentHashMap<>();

    public ClassFacts(LoadedClassBytes defined, Function<Class<?>, @Nullable Path> codeJar,
            Predicate<String> readAsFiled, Supplier<CacheStore> store) {
        this(defined, codeJar, readAsFiled, store, null);
    }

    ClassFacts(LoadedClassBytes defined, Function<Class<?>, @Nullable Path> codeJar, Predicate<String> readAsFiled,
            Supplier<CacheStore> store, @Nullable BiFunction<String, Predicate<String>, byte @Nullable []> recipes) {
        this.defined = defined;
        this.codeJar = codeJar;
        this.readAsFiled = readAsFiled;
        this.opener = store;
        this.recipes = recipes;
    }

    public enum Source {
        DEFINED,

        FILE
    }

    public static boolean isOf(byte[] bytes, long size, long crc) {
        if (size < 0 || bytes.length != size) {
            return false;
        }
        if ((DefinedClasses.findSum(bytes) & 0xFFFF_FFFFL) == crc) {
            return true;
        }
        CRC32 sum = new CRC32();
        sum.update(bytes);
        return sum.getValue() == crc;
    }

    public interface Codec<F> {
        void write(DataOutputStream out, F facts, Names names) throws IOException;

        F read(DataInputStream in, Names names) throws IOException;
    }

    public static final class Names {
        private final Map<String, Integer> numbers = new HashMap<>();
        private final List<String> names = new ArrayList<>();
        private final @Nullable Part part;

        public Names() {
            this.part = null;
        }

        private Names(Part part) {
            this.part = part;
        }

        public void write(DataOutputStream out, String name) throws IOException {
            Integer number = this.numbers.get(name);
            if (number == null) {
                number = this.names.size();
                this.numbers.put(name, number);
                this.names.add(name);
            }
            writeNumber(out, number);
        }

        public String read(DataInputStream in) throws IOException {
            int number = readNumber(in);
            if (this.part != null) {
                return this.part.findName(number);
            }
            if (number >= this.names.size()) {
                throw new IOException("no name " + number);
            }
            return this.names.get(number);
        }

        private void writeTable(DataOutputStream out) throws IOException {
            out.writeInt(this.names.size());
            for (String name : this.names) {
                out.writeUTF(name);
            }
        }

        private static void writeNumber(DataOutputStream out, int number) throws IOException {
            int left = number;
            while ((left & ~0x7F) != 0) {
                out.writeByte((left & 0x7F) | 0x80);
                left >>>= 7;
            }
            out.writeByte(left);
        }

        private static int readNumber(DataInputStream in) throws IOException {
            int number = 0;
            for (int shift = 0; shift < 32; shift += 7) {
                int part = in.readUnsignedByte();
                number |= (part & 0x7F) << shift;
                if ((part & 0x80) == 0) {
                    return number;
                }
            }
            throw new IOException("a number too long");
        }
    }

    public interface Afresh<F> {
        @Nullable Worked<F> work(Class<?> type, long size, long crc);
    }

    public interface Filed<F> {
        @Nullable Worked<F> work(long size, long crc);
    }

    public static final Codec<Set<String>> NAME_SET = new Codec<>() {
        @Override
        public void write(DataOutputStream out, Set<String> names, Names table) throws IOException {
            out.writeShort(names.size());
            for (String name : names) {
                table.write(out, name);
            }
        }

        @Override
        public Set<String> read(DataInputStream in, Names table) throws IOException {
            String[] names = new String[in.readUnsignedShort()];
            for (int at = 0; at < names.length; at++) {
                names[at] = table.read(in);
            }
            return Set.of(names);
        }
    };

    public record Worked<F>(F facts, boolean kept) {
    }

    public <F> Kind<F> kind(String keys, String told, Source source, Predicate<String> recipe, Codec<F> codec) {
        Kind<F> kind = new Kind<>(keys, told, source, name -> recipe.test(name)
                || name.startsWith("dev/moon/hotwire/redefine/ClassFacts"), codec, null, null);
        this.kinds.add(kind);
        return kind;
    }

    public <F> Kind<F> poolKind(String keys, String told, Predicate<String> recipe, Codec<F> codec,
            Predicate<String> patched, ToIntFunction<Class<?>> poolSize) {
        Kind<F> kind = new Kind<>(keys, told, Source.DEFINED, name -> recipe.test(name)
                || name.startsWith("dev/moon/hotwire/redefine/ClassFacts"), codec, patched, poolSize);
        this.kinds.add(kind);
        return kind;
    }

    public boolean isRebuilt(Class<?> type) {
        return this.defined.findKnown(type) != null;
    }

    byte @Nullable [] findUnarmed(Class<?> type) {
        return this.defined.findUnarmed(type, Type.getInternalName(type));
    }

    public void endLook() {
        CacheStore open = this.store;
        boolean put = false;
        for (Kind<?> kind : this.kinds) {
            put |= kind.end(open);
        }
        if (open != null && put) {
            open.flush();
        }
        for (Optional<ZipFile> listed : this.listings.values()) {
            listed.ifPresent(ClassFacts::close);
        }
        this.listings.clear();
    }

    private @Nullable ZipEntry findListed(Path jar, String file) {
        ZipFile open = this.listings.computeIfAbsent(jar, ClassFacts::open).orElse(null);
        try {
            return open == null ? null : open.getEntry(file);
        } catch (IllegalStateException e) {
            return null;
        }
    }

    private static Optional<ZipFile> open(Path jar) {
        try {
            return Optional.of(new ZipFile(jar.toFile()));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static void close(ZipFile open) {
        try {
            open.close();
        } catch (IOException e) {
        }
    }

    private CacheStore findStore() {
        CacheStore open = this.store;
        if (open == null) {
            synchronized (this) {
                open = this.store;
                if (open == null) {
                    open = this.opener.get();
                    this.store = open;
                }
            }
        }
        return open;
    }

    private record Facts<F>(long size, long crc, F facts) {
    }

    private static final class Kept<F> {
        private final String file;
        private final List<Part> stored;
        private final int parts;

        private final Map<String, Facts<F>> classes = new ConcurrentHashMap<>();
        private final Map<String, Facts<F>> added = new ConcurrentHashMap<>();

        Kept(String file, List<Part> stored, int parts) {
            this.file = file;
            this.stored = stored;
            this.parts = parts;
        }

        @Nullable Facts<F> find(String name, Codec<F> codec) {
            Facts<F> known = this.classes.get(name);
            for (int at = this.stored.size() - 1; known == null && at >= 0; at--) {
                Facts<F> read = this.stored.get(at).find(name, codec);
                if (read != null) {
                    known = Objects.requireNonNullElse(this.classes.putIfAbsent(name, read), read);
                }
            }
            return known;
        }

        Map<String, Facts<F>> readAll(Codec<F> codec) {
            Map<String, Facts<F>> all = new HashMap<>();
            for (Part part : this.stored) {
                part.readAll(codec, all);
            }
            all.putAll(this.classes);
            return all;
        }
    }

    private static final class Part {
        private final byte[] bytes;
        private final int[] nameStarts;
        private final @Nullable String[] names;
        private final int[] recordStarts;

        private final int[] slots;
        private final Names table;

        private Part(byte[] bytes, int[] nameStarts, int[] recordStarts, int[] slots) {
            this.bytes = bytes;
            this.nameStarts = nameStarts;
            this.names = new String[nameStarts.length];
            this.recordStarts = recordStarts;
            this.slots = slots;
            this.table = new Names(this);
        }

        static @Nullable Part index(byte[] bytes) {
            try {
                int at = 0;
                int count = readInt(bytes, at);
                at += 4;
                if (count < 0 || count > bytes.length / 2) {
                    return null;
                }
                int[] nameStarts = new int[count];
                for (int name = 0; name < count; name++) {
                    nameStarts[name] = at;
                    at += 2 + readShort(bytes, at);
                }
                int classes = readInt(bytes, at);
                at += 4;
                if (classes < 0 || classes > bytes.length / 22) {
                    return null;
                }
                int[] recordStarts = new int[classes];
                int[] slots = new int[Math.max(4, Integer.highestOneBit(Math.max(1, classes)) << 2)];
                for (int record = 0; record < classes; record++) {
                    recordStarts[record] = at;
                    int length = readShort(bytes, at);
                    int slot = hashBytes(bytes, at + 2, length) & (slots.length - 1);
                    at += 2 + length + 16;
                    int facts = readInt(bytes, at);
                    at += 4 + facts;
                    if (facts < 0 || at > bytes.length) {
                        return null;
                    }
                    while (slots[slot] != 0) {
                        slot = (slot + 1) & (slots.length - 1);
                    }
                    slots[slot] = record + 1;
                }
                return at == bytes.length ? new Part(bytes, nameStarts, recordStarts, slots) : null;
            } catch (ArrayIndexOutOfBoundsException e) {
                return null;
            }
        }

        <F> @Nullable Facts<F> find(String name, Codec<F> codec) {
            int mask = this.slots.length - 1;
            for (int slot = hashName(name) & mask; this.slots[slot] != 0; slot = (slot + 1) & mask) {
                int start = this.recordStarts[this.slots[slot] - 1];
                if (isName(this.bytes, start, name)) {
                    return this.read(start, codec);
                }
            }
            return null;
        }

        <F> void readAll(Codec<F> codec, Map<String, Facts<F>> into) {
            for (int start : this.recordStarts) {
                Facts<F> facts = this.read(start, codec);
                try {
                    if (facts != null) {
                        into.put(readUtf(this.bytes, start), facts);
                    }
                } catch (IOException e) {
                }
            }
        }

        private <F> @Nullable Facts<F> read(int start, Codec<F> codec) {
            int at = start + 2 + readShort(this.bytes, start);
            long size = readLong(this.bytes, at);
            long crc = readLong(this.bytes, at + 8);
            int length = readInt(this.bytes, at + 16);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(this.bytes, at + 20, length))) {
                return new Facts<>(size, crc, codec.read(in, this.table));
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        String findName(int number) throws IOException {
            if (number < 0 || number >= this.names.length) {
                throw new IOException("no name " + number);
            }
            String name = this.names[number];
            if (name == null) {
                name = readUtf(this.bytes, this.nameStarts[number]).intern();
                this.names[number] = name;
            }
            return name;
        }

        private static String readUtf(byte[] bytes, int start) throws IOException {
            int length = readShort(bytes, start);
            for (int at = start + 2; at < start + 2 + length; at++) {
                if (bytes[at] < 0) {
                    return new DataInputStream(new ByteArrayInputStream(bytes, start, 2 + length)).readUTF();
                }
            }
            return new String(bytes, start + 2, length, StandardCharsets.ISO_8859_1);
        }

        private static boolean isName(byte[] bytes, int start, String name) {
            int at = start + 2;
            int end = at + readShort(bytes, start);
            for (int one = 0; one < name.length(); one++) {
                char c = name.charAt(one);
                if (c >= 1 && c <= 0x7F) {
                    if (at >= end || bytes[at++] != (byte) c) {
                        return false;
                    }
                } else if (c <= 0x7FF) {
                    if (at + 2 > end || bytes[at++] != (byte) (0xC0 | (c >> 6))
                            || bytes[at++] != (byte) (0x80 | (c & 0x3F))) {
                        return false;
                    }
                } else if (at + 3 > end || bytes[at++] != (byte) (0xE0 | (c >> 12))
                        || bytes[at++] != (byte) (0x80 | ((c >> 6) & 0x3F))
                        || bytes[at++] != (byte) (0x80 | (c & 0x3F))) {
                    return false;
                }
            }
            return at == end;
        }

        private static int hashName(String name) {
            int hash = 0;
            for (int one = 0; one < name.length(); one++) {
                char c = name.charAt(one);
                if (c >= 1 && c <= 0x7F) {
                    hash = 31 * hash + c;
                } else if (c <= 0x7FF) {
                    hash = 31 * (31 * hash + (0xC0 | (c >> 6))) + (0x80 | (c & 0x3F));
                } else {
                    hash = 31 * (31 * (31 * hash + (0xE0 | (c >> 12))) + (0x80 | ((c >> 6) & 0x3F)))
                            + (0x80 | (c & 0x3F));
                }
            }
            return hash ^ (hash >>> 16);
        }

        private static int hashBytes(byte[] bytes, int start, int length) {
            int hash = 0;
            for (int at = start; at < start + length; at++) {
                hash = 31 * hash + (bytes[at] & 0xFF);
            }
            return hash ^ (hash >>> 16);
        }

        private static int readShort(byte[] bytes, int at) {
            return ((bytes[at] & 0xFF) << 8) | (bytes[at + 1] & 0xFF);
        }

        private static int readInt(byte[] bytes, int at) {
            return (readShort(bytes, at) << 16) | readShort(bytes, at + 2);
        }

        private static long readLong(byte[] bytes, int at) {
            return ((long) readInt(bytes, at) << 32) | (readInt(bytes, at + 4) & 0xFFFF_FFFFL);
        }
    }

    public final class Kind<F> {
        private final String keys;
        private final String told;
        private final Source source;
        private final Predicate<String> recipeClasses;
        private final Codec<F> codec;

        private final @Nullable Predicate<String> patched;
        private final @Nullable ToIntFunction<Class<?>> poolSize;

        private final Function<Path, Kept<F>> loader = this::load;
        private volatile byte @Nullable [] recipe;
        private volatile boolean recipeAsked;

        private final Map<Path, Kept<F>> jars = new ConcurrentHashMap<>();

        private final AtomicInteger found = new AtomicInteger();
        private final AtomicInteger worked = new AtomicInteger();
        private final AtomicInteger unkept = new AtomicInteger();
        private final AtomicInteger otherBytes = new AtomicInteger();
        private final Set<String> otherNamed = ConcurrentHashMap.newKeySet();

        private final Set<String> unkeptNamed = ConcurrentHashMap.newKeySet();

        private Kind(String keys, String told, Source source, Predicate<String> recipeClasses, Codec<F> codec,
                @Nullable Predicate<String> patched, @Nullable ToIntFunction<Class<?>> poolSize) {
            this.keys = keys;
            this.told = told;
            this.source = source;
            this.recipeClasses = recipeClasses;
            this.codec = codec;
            this.patched = patched;
            this.poolSize = poolSize;
        }

        public @Nullable F find(Class<?> type, Afresh<F> afresh) {
            String name = Type.getInternalName(type);
            String file = name + ".class";
            Path jar = null;
            long size = -1;
            long crc = -1;
            boolean filed = this.source == Source.FILE;
            if (!filed) {
                jar = ClassFacts.this.defined.findJarCopy(type, name);
                long sum = jar != null ? -1 : ClassFacts.this.defined.findDefinedSum(type, name);
                if (jar != null) {
                    ZipEntry listed = ClassPathIndex.findListed(file, jar);
                    if (listed != null) {
                        size = listed.getSize();
                        crc = listed.getCrc();
                    }
                } else if (sum >= 0) {
                    jar = ClassPathIndex.findJarOf(file);
                    if (jar == null) {
                        jar = ClassFacts.this.codeJar.apply(type);
                    }
                    if (jar != null) {
                        size = sum >>> 32;
                        crc = sum & 0xFFFF_FFFFL;
                    }
                } else {
                    filed = this.patched != null && !this.patched.test(name);
                }
            }
            if (filed) {
                jar = ClassFacts.this.readAsFiled.test(name) ? ClassFacts.this.codeJar.apply(type) : null;
                ZipEntry listed = jar == null ? null : ClassFacts.this.findListed(jar, file);
                if (listed != null && listed.getSize() >= 0 && listed.getCrc() >= 0) {
                    size = listed.getSize();
                    crc = listed.getCrc();
                }

                ToIntFunction<Class<?>> sizes = this.poolSize;
                int pool = sizes == null || this.source == Source.FILE || size < 0 ? 0 : sizes.applyAsInt(type);
                if (pool < 0) {
                    size = -1;
                } else if (pool > 0) {
                    crc |= ((long) pool << 32) | Long.MIN_VALUE;
                }
            }
            Kept<F> kept = this.findKeptOf(jar, size);
            F known = kept == null ? null : this.findKnown(kept, name, size, crc);
            if (known != null) {
                if (Flags.VERIFY_FACTS) {
                    this.verify(name, known, afresh.work(type, size, crc));
                }
                return known;
            }
            return this.keep(kept, name, jar, size, crc, afresh.work(type, size, crc));
        }

        public @Nullable F findFiled(Path jar, String internalName, Filed<F> afresh) {
            ZipEntry listed = this.source == Source.FILE && ClassFacts.this.readAsFiled.test(internalName)
                    ? ClassFacts.this.findListed(jar, internalName + ".class") : null;
            long size = -1;
            long crc = -1;
            if (listed != null && listed.getSize() >= 0 && listed.getCrc() >= 0) {
                size = listed.getSize();
                crc = listed.getCrc();
            }
            Path keyed = size < 0 ? null : jar;
            Kept<F> kept = this.findKeptOf(keyed, size);
            F known = kept == null ? null : this.findKnown(kept, internalName, size, crc);
            if (known != null) {
                if (Flags.VERIFY_FACTS) {
                    this.verify(internalName, known, afresh.work(size, crc));
                }
                return known;
            }
            return this.keep(kept, internalName, keyed, size, crc, afresh.work(size, crc));
        }

        private @Nullable Kept<F> findKeptOf(@Nullable Path jar, long size) {
            if (jar == null || size < 0 || this.findRecipe() == null) {
                return null;
            }
            Kept<F> kept = this.jars.get(jar);
            return kept != null ? kept : this.jars.computeIfAbsent(jar, this.loader);
        }

        private @Nullable F findKnown(Kept<F> kept, String name, long size, long crc) {
            Facts<F> known = kept.find(name, this.codec);
            if (known != null && known.size() == size && known.crc() == crc) {
                this.found.incrementAndGet();
                return known.facts();
            }
            if (known != null) {
                this.otherBytes.incrementAndGet();
                if (Flags.NAME_MISSES || this.otherNamed.size() < NAMED) {
                    this.otherNamed.add(name);
                }
            }
            return null;
        }

        private @Nullable F keep(@Nullable Kept<F> kept, String name, @Nullable Path jar, long size, long crc,
                @Nullable Worked<F> made) {
            if (made == null) {
                return null;
            }
            this.worked.incrementAndGet();
            if (kept == null) {
                this.unkept.incrementAndGet();
                if (Flags.NAME_MISSES) {
                    this.unkeptNamed.add(name + (jar == null ? " (no jar)" : size < 0 ? " (no size)" : " (no recipe)"));
                }
            } else if (made.kept()) {
                Facts<F> facts = new Facts<>(size, crc, made.facts());
                kept.classes.put(name, facts);
                kept.added.put(name, facts);
            }
            return made.facts();
        }

        private void verify(String name, F kept, @Nullable Worked<F> now) {
            if (now != null && !now.facts().equals(kept)) {
                LOGGER.warn("[Hotwire] {} of {} kept from before differ from what is worked out now: kept {}, now {}",
                        this.told, name, kept, now.facts());
            }
        }

        private boolean end(@Nullable CacheStore open) {
            int known = this.found.getAndSet(0);
            int afresh = this.worked.getAndSet(0);
            int unkeyed = this.unkept.getAndSet(0);
            int other = this.otherBytes.getAndSet(0);
            if (known + afresh > 0) {
                LOGGER.info("[Hotwire] {}: {} kept from before, {} worked out, {} of them with nothing to be kept by,"
                        + " {} kept for other bytes{}", this.told, known, afresh, unkeyed, other,
                        this.otherNamed.isEmpty() ? "" : " such as " + this.otherNamed);
            }
            this.otherNamed.clear();
            if (!this.unkeptNamed.isEmpty()) {
                LOGGER.info("[Hotwire] {} with nothing to be kept by: {}", this.told, this.unkeptNamed);
                this.unkeptNamed.clear();
            }
            boolean put = false;
            for (Kept<F> kept : this.jars.values()) {
                if (open != null && !kept.added.isEmpty()) {
                    put |= this.writeAdded(open, kept);
                }
            }
            this.jars.clear();
            return put;
        }

        private boolean writeAdded(CacheStore open, Kept<F> kept) {
            boolean whole = kept.parts + 1 > PARTS;
            byte[] written = this.write(whole ? kept.readAll(this.codec) : Map.copyOf(kept.added));
            if (written == null) {
                return false;
            }
            int part = whole ? 0 : kept.parts;
            open.remove(this.findKey(kept.file, part));
            open.put(this.findKey(kept.file, part), written, null);
            for (int gone = 1; whole && gone < kept.parts; gone++) {
                open.remove(this.findKey(kept.file, gone));
            }
            return true;
        }

        private Kept<F> load(Path jar) {
            String file = String.valueOf(jar.getFileName());
            List<Part> stored = new ArrayList<>();
            int parts = 0;
            for (byte[] bytes = this.findPart(file, 0); bytes != null; bytes = this.findPart(file, parts)) {
                parts++;
                Part part = Part.index(bytes);
                if (part != null) {
                    stored.add(part);
                }
            }
            return new Kept<>(file, stored, parts);
        }

        private byte @Nullable [] findPart(String file, int part) {
            return part >= PARTS ? null : ClassFacts.this.findStore().get(this.findKey(file, part), null);
        }

        private byte @Nullable [] write(Map<String, Facts<F>> classes) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            ByteArrayOutputStream one = new ByteArrayOutputStream();
            Names names = new Names();
            try (DataOutputStream out = new DataOutputStream(body); DataOutputStream facts = new DataOutputStream(one)) {
                out.writeInt(classes.size());
                for (Map.Entry<String, Facts<F>> entry : classes.entrySet()) {
                    Facts<F> kept = entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeLong(kept.size());
                    out.writeLong(kept.crc());
                    one.reset();
                    this.codec.write(facts, kept.facts(), names);
                    out.writeInt(one.size());
                    one.writeTo(out);
                }
            } catch (IOException e) {
                return null;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                names.writeTable(out);
                body.writeTo(out);
            } catch (IOException e) {
                return null;
            }
            return bytes.toByteArray();
        }

        private byte @Nullable [] findRecipe() {
            if (!this.recipeAsked) {
                BiFunction<String, Predicate<String>, byte @Nullable []> given = ClassFacts.this.recipes;
                this.recipe = given != null ? given.apply(this.keys, this.recipeClasses)
                        : CodeRecipe.find(this.keys, this.recipeClasses, ClassFacts.this.findStore());
                this.recipeAsked = true;
            }
            return this.recipe;
        }

        private CacheKey findKey(String file, int part) {
            byte[] code = this.findRecipe();
            return CacheKey.of(this.keys).add(code == null ? new byte[0] : code).add(file).add(part).build();
        }
    }
}
