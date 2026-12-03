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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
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

        private void readTable(DataInputStream in) throws IOException {
            int count = in.readInt();
            for (int one = 0; one < count; one++) {
                this.names.add(in.readUTF().intern());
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
                || name.startsWith("dev/moon/hotwire/redefine/ClassFacts"), codec);
        this.kinds.add(kind);
        return kind;
    }

    public boolean isRebuilt(Class<?> type) {
        return this.defined.findKnown(type) != null;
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
        private final Map<String, Facts<F>> classes;
        private final int parts;
        private final Map<String, Facts<F>> added = new ConcurrentHashMap<>();

        Kept(String file, Map<String, Facts<F>> classes, int parts) {
            this.file = file;
            this.classes = classes;
            this.parts = parts;
        }
    }

    public final class Kind<F> {
        private final String keys;
        private final String told;
        private final Source source;
        private final Predicate<String> recipeClasses;
        private final Codec<F> codec;
        private volatile byte @Nullable [] recipe;
        private volatile boolean recipeAsked;

        private final Map<Path, Kept<F>> jars = new ConcurrentHashMap<>();

        private final AtomicInteger found = new AtomicInteger();
        private final AtomicInteger worked = new AtomicInteger();
        private final AtomicInteger unkept = new AtomicInteger();
        private final AtomicInteger otherBytes = new AtomicInteger();
        private final Set<String> otherNamed = ConcurrentHashMap.newKeySet();

        private Kind(String keys, String told, Source source, Predicate<String> recipeClasses, Codec<F> codec) {
            this.keys = keys;
            this.told = told;
            this.source = source;
            this.recipeClasses = recipeClasses;
            this.codec = codec;
        }

        public @Nullable F find(Class<?> type, Afresh<F> afresh) {
            String name = Type.getInternalName(type);
            String file = name + ".class";
            Path jar = this.source == Source.FILE ? null : ClassFacts.this.defined.findJarCopy(type);
            long size = -1;
            long crc = -1;
            if (this.source == Source.FILE) {
                jar = ClassFacts.this.readAsFiled.test(name) ? ClassFacts.this.codeJar.apply(type) : null;
                ZipEntry listed = jar == null ? null : ClassFacts.this.findListed(jar, file);
                if (listed != null && listed.getSize() >= 0 && listed.getCrc() >= 0) {
                    size = listed.getSize();
                    crc = listed.getCrc();
                }
            } else if (jar != null) {
                ZipEntry listed = ClassPathIndex.findListed(file, jar);
                if (listed != null) {
                    size = listed.getSize();
                    crc = listed.getCrc();
                }
            } else {
                long sum = ClassFacts.this.defined.findDefinedSum(type);
                jar = sum < 0 ? null : ClassPathIndex.findJarOf(file);
                if (jar == null && sum >= 0) {
                    jar = ClassFacts.this.codeJar.apply(type);
                }
                if (jar != null) {
                    size = sum >>> 32;
                    crc = sum & 0xFFFF_FFFFL;
                }
            }
            long keptSize = size;
            long keptCrc = crc;
            return this.findKept(name, jar, size, crc, () -> afresh.work(type, keptSize, keptCrc));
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
            long keptSize = size;
            long keptCrc = crc;
            return this.findKept(internalName, size < 0 ? null : jar, size, crc, () -> afresh.work(keptSize, keptCrc));
        }

        private @Nullable F findKept(String name, @Nullable Path jar, long size, long crc,
                Supplier<@Nullable Worked<F>> afresh) {
            Kept<F> kept = null;
            if (jar != null && size >= 0 && this.findRecipe() != null) {
                kept = this.jars.computeIfAbsent(jar, this::load);
                Facts<F> known = kept.classes.get(name);
                if (known != null && known.size() == size && known.crc() == crc) {
                    this.found.incrementAndGet();
                    if (Flags.VERIFY_FACTS) {
                        this.verify(name, known.facts(), afresh);
                    }
                    return known.facts();
                }
                if (known != null) {
                    this.otherBytes.incrementAndGet();
                    if (this.otherNamed.size() < NAMED) {
                        this.otherNamed.add(name);
                    }
                }
            }
            Worked<F> made = afresh.get();
            if (made == null) {
                return null;
            }
            this.worked.incrementAndGet();
            if (kept == null) {
                this.unkept.incrementAndGet();
            } else if (made.kept()) {
                Facts<F> facts = new Facts<>(size, crc, made.facts());
                kept.classes.put(name, facts);
                kept.added.put(name, facts);
            }
            return made.facts();
        }

        private void verify(String name, F kept, Supplier<@Nullable Worked<F>> afresh) {
            Worked<F> now = afresh.get();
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
            byte[] written = this.write(Map.copyOf(whole ? kept.classes : kept.added));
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
            Map<String, Facts<F>> classes = new ConcurrentHashMap<>();
            int parts = 0;
            for (byte[] stored = this.findPart(file, 0); stored != null; stored = this.findPart(file, parts)) {
                parts++;
                Map<String, Facts<F>> read = new HashMap<>();
                try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored))) {
                    Names names = new Names();
                    names.readTable(in);
                    int count = in.readInt();
                    for (int one = 0; one < count; one++) {
                        String name = in.readUTF();
                        long size = in.readLong();
                        long crc = in.readLong();
                        read.put(name, new Facts<>(size, crc, this.codec.read(in, names)));
                    }
                } catch (IOException | RuntimeException e) {
                    continue;
                }
                classes.putAll(read);
            }
            return new Kept<>(file, classes, parts);
        }

        private byte @Nullable [] findPart(String file, int part) {
            return part >= PARTS ? null : ClassFacts.this.findStore().get(this.findKey(file, part), null);
        }

        private byte @Nullable [] write(Map<String, Facts<F>> classes) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            Names names = new Names();
            try (DataOutputStream out = new DataOutputStream(body)) {
                out.writeInt(classes.size());
                for (Map.Entry<String, Facts<F>> one : classes.entrySet()) {
                    Facts<F> facts = one.getValue();
                    out.writeUTF(one.getKey());
                    out.writeLong(facts.size());
                    out.writeLong(facts.crc());
                    this.codec.write(out, facts.facts(), names);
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
