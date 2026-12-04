package dev.moon.hotwire.redefine;

import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class DefinedClasses {
    private static final Logger LOGGER = LoggerFactory.getLogger(DefinedClasses.class);

    private static final int LENGTH_BITS = 24;
    private static final long LENGTH_MASK = (1L << LENGTH_BITS) - 1;
    private static final String PREFIX = "hotwire-classes";
    private static final byte FLIP = 0x5A;

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    private static final class Entry {
        volatile long place = -1;

        long room = -1;

        volatile @Nullable Path jar;

        volatile long sum = -1;

        volatile long inGame;
    }

    private static final long IN_GAME = 1L << 32;
    private final @Nullable Jars jars;

    interface Jars {
        @Nullable Path findWithSame(String name, byte[] bytes);

        byte @Nullable [] read(String name, Path jar);
    }

    DefinedClasses() {
        this(null);
    }

    DefinedClasses(@Nullable Jars jars) {
        this.jars = jars;
    }
    private @Nullable RandomAccessFile file;
    private @Nullable Path path;
    private boolean closed;

    private byte @Nullable [] block;
    private int blockLength;
    private long blockAt;

    private static final int BLOCK = (1 << 19) - 64;

    private boolean writing;

    private static final ThreadLocal<Boolean> ASKING = new ThreadLocal<>();
    private long end;

    @CanIgnoreReturnValue
    boolean put(String name, byte[] bytes) {
        if (this.closed || bytes.length > LENGTH_MASK || ASKING.get() != null) {
            return false;
        }
        Path jar = null;
        if (this.jars != null) {
            ASKING.set(Boolean.TRUE);
            try {
                jar = this.jars.findWithSame(name, bytes);
            } finally {
                ASKING.remove();
            }
        }

        return this.putFound(name, bytes, jar, jar != null ? -1 : findSum(bytes));
    }

    private synchronized boolean putFound(String name, byte[] bytes, @Nullable Path jar, long sum) {
        if (this.closed || this.writing) {
            return false;
        }
        this.writing = true;
        try {
            Entry of = this.entries.computeIfAbsent(name, made -> new Entry());
            if (jar != null) {
                of.jar = jar;
                of.place = -1;
                of.sum = -1;
                return false;
            }
            of.jar = null;
            long room = of.room;
            if (room >= 0 && bytes.length <= (room & LENGTH_MASK)) {
                long lay = room >>> LENGTH_BITS;
                if (lay >= this.blockAt) {
                    System.arraycopy(bytes, 0, this.findBlock(), (int) (lay - this.blockAt), bytes.length);
                } else {
                    RandomAccessFile into = this.open();
                    into.seek(lay);
                    into.write(flip(bytes.clone(), bytes.length));
                }
                of.place = lay << LENGTH_BITS | bytes.length;
                of.sum = sum;
                return true;
            }
            if (this.blockLength + bytes.length > BLOCK) {
                this.writeBlock();
            }
            long at = this.end;
            if (bytes.length > BLOCK) {
                RandomAccessFile into = this.open();
                into.seek(at);
                into.write(flip(bytes.clone(), bytes.length));
                this.blockAt = at + bytes.length;
            } else {
                System.arraycopy(bytes, 0, this.findBlock(), this.blockLength, bytes.length);
                this.blockLength += bytes.length;
            }
            this.end = at + bytes.length;
            of.place = at << LENGTH_BITS | bytes.length;
            of.room = of.place;
            of.sum = sum;
            return true;
        } catch (IOException | RuntimeException e) {
            this.closed = true;

            long lost = this.blockAt;
            for (Entry of : this.entries.values()) {
                if (of.place >= 0 && of.place >>> LENGTH_BITS >= lost) {
                    of.place = -1;
                }
                of.room = -1;
            }
            LOGGER.warn("[Hotwire] the classes defined from now on are not kept: their file could not be written, so"
                    + " a class the JVM will not give back cannot be switched", e);
            return false;
        } finally {
            this.writing = false;
        }
    }

    private byte[] findBlock() {
        byte[] made = this.block;
        if (made == null) {
            made = new byte[BLOCK];
            this.block = made;
        }
        return made;
    }

    private void writeBlock() throws IOException {
        if (this.blockLength == 0) {
            return;
        }
        RandomAccessFile into = this.open();
        into.seek(this.blockAt);
        into.write(flip(this.findBlock(), this.blockLength), 0, this.blockLength);
        this.blockAt += this.blockLength;
        this.blockLength = 0;
    }

    private static byte[] flip(byte[] bytes, int length) {
        for (int i = 0; i < length; i++) {
            bytes[i] ^= FLIP;
        }
        return bytes;
    }

    private RandomAccessFile open() throws IOException {
        RandomAccessFile into = this.file;
        if (into == null) {
            Path folder = Path.of(System.getProperty("java.io.tmpdir"));
            deleteLeftBehind(folder);

            Path made = Files.createFile(folder.resolve(PREFIX + ProcessHandle.current().pid() + "-"
                    + Integer.toHexString(System.identityHashCode(this)) + "-" + System.nanoTime() + ".tmp"));
            made.toFile().deleteOnExit();
            into = new RandomAccessFile(made.toFile(), "rw");
            this.file = into;
            this.path = made;
        }
        return into;
    }

    synchronized void close() {
        this.closed = true;
        this.entries.clear();
        RandomAccessFile into = this.file;
        Path made = this.path;
        this.file = null;
        this.path = null;
        try {
            if (into != null) {
                into.close();
            }
            if (made != null) {
                Files.deleteIfExists(made);
            }
        } catch (IOException e) {
            LOGGER.info("[Hotwire] the classes' file stays until the next start: {}", e.toString());
        }
    }

    private static void deleteLeftBehind(Path folder) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, PREFIX + "*.{bin,tmp}")) {
            for (Path file : files) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                }
            }
        } catch (IOException e) {
        }
    }

    void markInGame(String name, int loader) {
        Entry of = this.entries.get(name);
        if (of != null) {
            of.inGame = IN_GAME | (loader & 0xFFFF_FFFFL);
        }
    }

    boolean isInGame(String name, int loader) {
        Entry of = this.entries.get(name);
        return of != null && of.inGame == (IN_GAME | (loader & 0xFFFF_FFFFL));
    }

    boolean takeInGame(String name, int loader) {
        Entry of = this.entries.get(name);
        if (of == null) {
            return false;
        }
        long was = of.inGame;
        of.inGame = 0;
        return was == (IN_GAME | (loader & 0xFFFF_FFFFL));
    }

    void forgetInGame(String name) {
        Entry of = this.entries.get(name);
        if (of != null) {
            of.inGame = 0;
        }
    }

    long findSum(String name) {
        Entry of = this.entries.get(name);
        return of == null || of.place < 0 ? -1 : of.sum;
    }

    static long findSum(byte[] bytes) {
        CRC32 sum = new CRC32();
        int from = 0;
        for (int at : findSessions(bytes)) {
            sum.update(bytes, from, at - from);
            from = at + UUID_LENGTH;
        }
        sum.update(bytes, from, bytes.length - from);
        return (long) bytes.length << 32 | sum.getValue();
    }

    private static final int UUID_LENGTH = 36;
    private static final int[] NONE = {};
    private static final byte[] MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;"
            .getBytes(StandardCharsets.UTF_8);

    static int[] findSessions(byte[] bytes) {
        if (bytes.length < 10 || !ClassBytes.mentions(bytes, MERGED)) {
            return NONE;
        }
        int[] found = NONE;
        int count = 0;
        try {
            int size = ((bytes[8] & 0xff) << 8) | (bytes[9] & 0xff);
            int at = 10;
            for (int index = 1; index < size; index++) {
                int tag = bytes[at];
                switch (tag) {
                    case 1 -> {
                        int length = ((bytes[at + 1] & 0xff) << 8) | (bytes[at + 2] & 0xff);
                        if (length == UUID_LENGTH && isUuid(bytes, at + 3)) {
                            found = count == found.length ? Arrays.copyOf(found, count + 2) : found;
                            found[count++] = at + 3;
                        }
                        at += 3 + length;
                    }
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> at += 5;
                    case 5, 6 -> {
                        at += 9;
                        index++;
                    }
                    case 7, 8, 16, 19, 20 -> at += 3;
                    case 15 -> at += 4;
                    default -> {
                        return NONE;
                    }
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            return NONE;
        }
        return count == found.length ? found : Arrays.copyOf(found, count);
    }

    private static boolean isUuid(byte[] bytes, int from) {
        for (int at = 0; at < UUID_LENGTH; at++) {
            byte one = bytes[from + at];
            boolean dash = at == 8 || at == 13 || at == 18 || at == 23;
            if (dash ? one != '-' : !((one >= '0' && one <= '9') || (one >= 'a' && one <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    @Nullable Path findJar(String name) {
        Entry of = this.entries.get(name);
        return of == null ? null : of.jar;
    }

    synchronized void putIfAbsent(String name, byte[] bytes) {
        if (!this.has(name)) {
            this.put(name, bytes);
        }
    }

    boolean has(String name) {
        Entry of = this.entries.get(name);
        return of != null && (of.place >= 0 || of.jar != null);
    }

    synchronized long getLength() {
        return this.end;
    }

    void writeFrom(Path jar) {
        Jars from = this.jars;
        if (from == null) {
            return;
        }
        for (Map.Entry<String, Entry> left : this.entries.entrySet()) {
            if (jar.equals(left.getValue().jar)) {
                byte[] bytes = from.read(left.getKey(), jar);
                if (bytes != null) {
                    this.putHere(left.getKey(), bytes);
                }
            }
        }
    }

    private synchronized void putHere(String name, byte[] bytes) {
        if (this.closed || this.writing || bytes.length > LENGTH_MASK) {
            return;
        }
        this.writing = true;
        try {
            if (this.blockLength + bytes.length > BLOCK) {
                this.writeBlock();
            }
            long at = this.end;
            if (bytes.length > BLOCK) {
                RandomAccessFile into = this.open();
                into.seek(at);
                into.write(flip(bytes.clone(), bytes.length));
                this.blockAt = at + bytes.length;
            } else {
                System.arraycopy(bytes, 0, this.findBlock(), this.blockLength, bytes.length);
                this.blockLength += bytes.length;
            }
            this.end = at + bytes.length;
            Entry of = this.entries.computeIfAbsent(name, made -> new Entry());
            of.place = at << LENGTH_BITS | bytes.length;
            of.room = of.place;
            of.sum = findSum(bytes);
            of.jar = null;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {} could not be kept as its jar left the path", name, e);
        } finally {
            this.writing = false;
        }
    }

    byte @Nullable [] find(String name) {
        Path jar;
        synchronized (this) {
            Entry of = this.entries.get(name);
            jar = of == null ? null : of.jar;
            if (jar == null || this.jars == null) {
                return this.findWritten(name, of);
            }
        }
        return Objects.requireNonNull(this.jars).read(name, jar);
    }

    private byte @Nullable [] findWritten(String name, @Nullable Entry of) {
        long place = of == null ? -1 : of.place;
        if (place < 0) {
            return null;
        }
        byte[] bytes = new byte[(int) (place & LENGTH_MASK)];
        long at = place >>> LENGTH_BITS;
        if (at >= this.blockAt && at + bytes.length <= this.blockAt + this.blockLength) {
            System.arraycopy(this.findBlock(), (int) (at - this.blockAt), bytes, 0, bytes.length);
            return bytes;
        }
        RandomAccessFile from = this.file;
        if (from == null) {
            return null;
        }
        try {
            from.seek(at);
            from.readFully(bytes);
            return flip(bytes, bytes.length);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the bytes {} was defined with could not be read back", name, e);
            return null;
        }
    }
}
