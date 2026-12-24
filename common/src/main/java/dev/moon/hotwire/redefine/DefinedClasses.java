package dev.moon.hotwire.redefine;

import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Objects;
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

    private int[] table = new int[16];
    private int rows;
    private long[] hashes = new long[8];

    private long[] rooms = new long[8];

    private int[] lengths = new int[8];

    private int[] sums = new int[8];

    private @Nullable Path[] leftIn = new Path[8];

    private @Nullable String[] armedFor = new String[8];

    private long[] inGame = new long[8];

    private static final long IN_GAME = 1L << 32;
    private final @Nullable Jars jars;

    interface Jars {
        @Nullable Path findWithSame(String name, byte[] bytes);

        byte @Nullable [] read(String name, Path jar);

        default byte @Nullable [] readArmed(String name, Path jar, String mod) {
            return null;
        }

        Collection<String> list(Path jar);
    }

    DefinedClasses() {
        this(null);
    }

    DefinedClasses(@Nullable Jars jars) {
        this.jars = jars;
    }
    private @Nullable RandomAccessFile file;

    private @Nullable RandomAccessFile readFrom;

    private long rewrites;
    private @Nullable Path path;
    private boolean closed;

    private byte @Nullable [] block;
    private int blockLength;
    private long blockAt;

    private static final int BLOCK = (1 << 19) - 64;

    private boolean writing;

    private static final ThreadLocal<Boolean> ASKING = new ThreadLocal<>();
    private long end;

    private long writes;
    private long writeNanos;
    private long slowestWrite;

    @CanIgnoreReturnValue
    boolean put(String name, byte[] bytes) {
        return this.put(name, bytes, false);
    }

    private boolean put(String name, byte[] bytes, boolean onlyIfAbsent) {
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

        long sum = jar != null ? -1 : findSum(bytes);
        synchronized (this) {
            return !(onlyIfAbsent && this.has(name)) && this.putFound(name, bytes, jar, sum);
        }
    }

    private synchronized boolean putFound(String name, byte[] bytes, @Nullable Path jar, long sum) {
        if (this.closed || this.writing) {
            return false;
        }
        this.writing = true;
        try {
            if (jar != null) {
                int row = this.findRow(name, true);
                this.leftIn[row] = jar;
                this.armedFor[row] = null;
                this.lengths[row] = -1;
                return false;
            }
            int was = this.findRow(name, false);
            long room = was < 0 ? -1 : this.rooms[was];
            if (room >= 0 && bytes.length <= (room & LENGTH_MASK)) {
                long lay = room >>> LENGTH_BITS;
                if (lay >= this.blockAt) {
                    System.arraycopy(bytes, 0, this.findBlock(), (int) (lay - this.blockAt), bytes.length);
                } else {
                    RandomAccessFile into = this.open();
                    into.seek(lay);
                    this.rewrites++;
                    into.write(flip(bytes.clone(), bytes.length));
                }
            } else {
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
                room = at << LENGTH_BITS | bytes.length;
            }
            this.setWritten(this.findRow(name, true), room, bytes.length, sum);
            return true;
        } catch (IOException | RuntimeException e) {
            this.closed = true;

            long lost = this.blockAt;
            for (int row = 0; row < this.rows; row++) {
                if (this.lengths[row] >= 0 && this.armedFor[row] == null && this.rooms[row] >>> LENGTH_BITS >= lost) {
                    this.lengths[row] = -1;
                }
            }

            if (e instanceof IOException) {
                LOGGER.info("[Hotwire] the classes defined from now on are not kept: their file could not be written"
                        + " ({}), so a class the JVM will not give back cannot be switched", e.toString());
            } else {
                LOGGER.warn("[Hotwire] the classes defined from now on are not kept: their file could not be written,"
                        + " so a class the JVM will not give back cannot be switched", e);
            }
            return false;
        } finally {
            this.writing = false;
        }
    }

    private void setWritten(int row, long room, int length, long sum) {
        this.leftIn[row] = null;
        this.armedFor[row] = null;
        this.rooms[row] = room;
        this.lengths[row] = length;
        this.sums[row] = (int) sum;
    }

    private int findRow(String name, boolean make) {
        long hash = hash(name);
        int mask = this.table.length - 1;
        int at = findHome(hash) & mask;
        for (int row = this.table[at] - 1; row >= 0; row = this.table[at] - 1) {
            if (this.hashes[row] == hash) {
                return row;
            }
            at = (at + 1) & mask;
        }
        if (!make) {
            return -1;
        }
        if (this.rows == this.hashes.length) {
            int more = this.rows + (this.rows >> 1);
            this.hashes = Arrays.copyOf(this.hashes, more);
            this.rooms = Arrays.copyOf(this.rooms, more);
            this.lengths = Arrays.copyOf(this.lengths, more);
            this.sums = Arrays.copyOf(this.sums, more);
            this.leftIn = Arrays.copyOf(this.leftIn, more);
            this.armedFor = Arrays.copyOf(this.armedFor, more);
            this.inGame = Arrays.copyOf(this.inGame, more);
        }
        int row = this.rows++;
        this.hashes[row] = hash;
        this.rooms[row] = -1;
        this.lengths[row] = -1;
        this.table[at] = row + 1;
        if (this.rows * 2 > this.table.length) {
            int[] grown = new int[this.table.length * 2];
            int grownMask = grown.length - 1;
            for (int each = 0; each < this.rows; each++) {
                int to = findHome(this.hashes[each]) & grownMask;
                while (grown[to] != 0) {
                    to = (to + 1) & grownMask;
                }
                grown[to] = each + 1;
            }
            this.table = grown;
        }
        return row;
    }

    private static int findHome(long hash) {
        return (int) (hash ^ (hash >>> 32));
    }

    private static long hash(String name) {
        long hash = 0xcbf29ce484222325L;
        for (int at = 0; at < name.length(); at++) {
            hash = (hash ^ name.charAt(at)) * 0x100000001b3L;
        }
        return hash;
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
        long began = System.nanoTime();
        into.write(flip(this.findBlock(), this.blockLength), 0, this.blockLength);
        long took = System.nanoTime() - began;
        this.writes++;
        this.writeNanos += took;
        this.slowestWrite = Math.max(this.slowestWrite, took);
        this.blockAt += this.blockLength;
        this.blockLength = 0;
    }

    synchronized long[] takeWrites() {
        long[] taken = {this.writes, this.writeNanos, this.slowestWrite};
        this.writes = 0;
        this.writeNanos = 0;
        this.slowestWrite = 0;
        return taken;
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
            this.readFrom = new RandomAccessFile(made.toFile(), "r");
            this.path = made;
        }
        return into;
    }

    synchronized void close() {
        this.closed = true;
        this.table = new int[16];
        this.rows = 0;
        this.hashes = new long[8];
        this.rooms = new long[8];
        this.lengths = new int[8];
        this.sums = new int[8];
        this.leftIn = new Path[8];
        this.inGame = new long[8];
        RandomAccessFile into = this.file;
        RandomAccessFile from = this.readFrom;
        Path made = this.path;
        this.file = null;
        this.readFrom = null;
        this.path = null;
        try {
            if (into != null) {
                into.close();
            }
            if (from != null) {
                from.close();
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

    synchronized void markInGame(String name, int loader) {
        int row = this.findRow(name, false);
        if (row >= 0) {
            this.inGame[row] = IN_GAME | (loader & 0xFFFF_FFFFL);
        }
    }

    synchronized boolean isInGame(String name, int loader) {
        int row = this.findRow(name, false);
        return row >= 0 && this.inGame[row] == (IN_GAME | (loader & 0xFFFF_FFFFL));
    }

    synchronized boolean takeInGame(String name, int loader) {
        int row = this.findRow(name, false);
        if (row < 0) {
            return false;
        }
        long was = this.inGame[row];
        this.inGame[row] = 0;
        return was == (IN_GAME | (loader & 0xFFFF_FFFFL));
    }

    synchronized void forgetInGame(String name) {
        int row = this.findRow(name, false);
        if (row >= 0) {
            this.inGame[row] = 0;
        }
    }

    synchronized long findSum(String name) {
        int row = this.findRow(name, false);
        return row < 0 || this.lengths[row] < 0 ? -1
                : (long) this.lengths[row] << 32 | (this.sums[row] & 0xFFFF_FFFFL);
    }

    static long findSum(byte[] bytes) {
        CRC32 sum = new CRC32();
        int from = 0;
        int[] skips = findSessions(bytes);
        for (int at = 0; at < skips.length; at += 2) {
            sum.update(bytes, from, skips[at] - from);
            from = skips[at] + skips[at + 1];
        }
        sum.update(bytes, from, bytes.length - from);
        return (long) bytes.length << 32 | sum.getValue();
    }

    private static final int UUID_LENGTH = 36;

    static final int TOKEN_LENGTH = 6;
    private static final int[] NONE = {};
    private static final byte[] MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;"
            .getBytes(StandardCharsets.UTF_8);

    private static final byte[] PROXY = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinProxy;"
            .getBytes(StandardCharsets.UTF_8);

    static int[] findSessions(byte[] bytes) {
        if (bytes.length < 10 || (!ClassBytes.mentions(bytes, MERGED) && !ClassBytes.mentions(bytes, PROXY))) {
            return NONE;
        }
        int[] uuids = NONE;
        int uuidCount = 0;
        int[] named = NONE;
        int namedCount = 0;
        try {
            int size = ((bytes[8] & 0xff) << 8) | (bytes[9] & 0xff);
            int at = 10;
            for (int index = 1; index < size; index++) {
                int tag = bytes[at];
                switch (tag) {
                    case 1 -> {
                        int length = ((bytes[at + 1] & 0xff) << 8) | (bytes[at + 2] & 0xff);
                        int text = at + 3;
                        if (length == UUID_LENGTH && isUuid(bytes, text)) {
                            uuids = uuidCount == uuids.length ? Arrays.copyOf(uuids, uuidCount + 2) : uuids;
                            uuids[uuidCount++] = text;
                        } else {
                            for (int from = text + 2; from + TOKEN_LENGTH < text + length; from++) {
                                if (isNamedBy(bytes, text, from)) {
                                    named = namedCount == named.length ? Arrays.copyOf(named, namedCount + 4) : named;
                                    named[namedCount++] = from;
                                }
                            }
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
        return joinSessions(bytes, uuids, uuidCount, named, namedCount);
    }

    private static boolean isNamedBy(byte[] bytes, int text, int from) {
        if (bytes[from + TOKEN_LENGTH] != '$') {
            return false;
        }
        for (int at = from; at < from + TOKEN_LENGTH; at++) {
            byte one = bytes[at];
            if (!((one >= '0' && one <= '9') || (one >= 'a' && one <= 'f'))) {
                return false;
            }
        }
        boolean after = (bytes[from - 2] == 'm' || bytes[from - 2] == 'f') && bytes[from - 1] == 'd';
        boolean prefixed = from - 3 >= text && bytes[from - 3] == 'm' && bytes[from - 2] == 'd'
                && bytes[from - 1] == '$';
        return after || prefixed;
    }

    private static int[] joinSessions(byte[] bytes, int[] uuids, int uuidCount, int[] named, int namedCount) {
        if (uuidCount == 0) {
            return NONE;
        }
        int[] joined = new int[(uuidCount + namedCount) * 2];
        int count = 0;
        int nextUuid = 0;
        for (int at = 0; at <= namedCount; at++) {
            int name = at < namedCount ? named[at] : Integer.MAX_VALUE;
            while (nextUuid < uuidCount && uuids[nextUuid] < name) {
                joined[count++] = uuids[nextUuid++];
                joined[count++] = UUID_LENGTH;
            }
            if (at < namedCount && isEndOfAny(bytes, name, uuids, uuidCount)) {
                joined[count++] = name;
                joined[count++] = TOKEN_LENGTH;
            }
        }
        return count == joined.length ? joined : Arrays.copyOf(joined, count);
    }

    private static boolean isEndOfAny(byte[] bytes, int from, int[] uuids, int uuidCount) {
        for (int one = 0; one < uuidCount; one++) {
            if (Arrays.equals(bytes, from, from + TOKEN_LENGTH, bytes, uuids[one] + UUID_LENGTH - TOKEN_LENGTH,
                    uuids[one] + UUID_LENGTH)) {
                return true;
            }
        }
        return false;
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

    synchronized @Nullable Path findJar(String name) {
        int row = this.findRow(name, false);
        return row < 0 || this.armedFor[row] != null ? null : this.leftIn[row];
    }

    synchronized @Nullable Path findArmedJar(String name) {
        int row = this.findRow(name, false);
        return row < 0 || this.armedFor[row] == null ? null : this.leftIn[row];
    }

    @CanIgnoreReturnValue
    boolean putArmed(String name, byte[] unarmed, byte[] armed, String mod) {
        if (this.closed || armed.length > LENGTH_MASK || ASKING.get() != null) {
            return false;
        }
        Path jar = null;
        if (this.jars != null) {
            ASKING.set(Boolean.TRUE);
            try {
                jar = this.jars.findWithSame(name, unarmed);
            } finally {
                ASKING.remove();
            }
        }
        long sum = DefinedClasses.findSum(armed);
        if (jar == null) {
            return this.putFound(name, armed, null, sum);
        }
        this.putLeftArmed(name, jar, mod, sum);
        return false;
    }

    private synchronized void putLeftArmed(String name, Path jar, String mod, long sum) {
        if (this.closed || this.writing) {
            return;
        }
        int row = this.findRow(name, true);
        this.leftIn[row] = jar;
        this.armedFor[row] = mod;
        this.rooms[row] = -1;
        this.lengths[row] = (int) (sum >>> 32);
        this.sums[row] = (int) sum;
    }

    private synchronized boolean isLeftIn(String name, Path jar) {
        int row = this.findRow(name, false);
        return row >= 0 && jar.equals(this.leftIn[row]);
    }

    void putIfAbsent(String name, byte[] bytes) {
        if (!this.has(name)) {
            this.put(name, bytes, true);
        }
    }

    synchronized boolean has(String name) {
        int row = this.findRow(name, false);
        return row >= 0 && (this.lengths[row] >= 0 || this.leftIn[row] != null);
    }

    synchronized long getLength() {
        return this.end;
    }

    void writeFrom(Path jar) {
        Jars from = this.jars;
        if (from == null) {
            return;
        }
        for (String name : from.list(jar)) {
            if (this.isLeftIn(name, jar)) {
                byte[] bytes = this.find(name);
                if (bytes != null) {
                    this.putHere(name, bytes);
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
            this.setWritten(this.findRow(name, true), at << LENGTH_BITS | bytes.length, bytes.length, findSum(bytes));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {} could not be kept as its jar left the path", name, e);
        } finally {
            this.writing = false;
        }
    }

    byte @Nullable [] find(String name) {
        while (true) {
            Path jar;
            String mod;
            byte[] bytes;
            long at;
            long sum;
            long had;
            RandomAccessFile from;
            synchronized (this) {
                int row = this.findRow(name, false);
                jar = row < 0 ? null : this.leftIn[row];
                if (jar == null && (row < 0 || this.lengths[row] < 0)) {
                    return null;
                }
                mod = this.armedFor[row];
                sum = (long) this.lengths[row] << 32 | (this.sums[row] & 0xFFFF_FFFFL);
                bytes = new byte[jar != null ? 0 : this.lengths[row]];
                at = this.rooms[row] >>> LENGTH_BITS;
                if (jar == null && at >= this.blockAt && at + bytes.length <= this.blockAt + this.blockLength) {
                    System.arraycopy(this.findBlock(), (int) (at - this.blockAt), bytes, 0, bytes.length);
                    return bytes;
                }
                had = this.rewrites;
                from = this.readFrom;
            }
            if (jar != null) {
                return this.readLeft(name, jar, mod, sum);
            }
            if (from == null) {
                return null;
            }
            try {
                synchronized (from) {
                    from.seek(at);
                    from.readFully(bytes);
                }
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] the bytes {} was defined with could not be read back", name, e);
                return null;
            }
            synchronized (this) {
                if (this.rewrites == had) {
                    return flip(bytes, bytes.length);
                }
            }
        }
    }

    private byte @Nullable [] readLeft(String name, Path jar, @Nullable String mod, long sum) {
        Jars from = Objects.requireNonNull(this.jars);
        if (mod == null) {
            return from.read(name, jar);
        }

        byte[] armed = from.readArmed(name, jar, mod);
        if (armed != null && DefinedClasses.findSum(armed) == sum) {
            return armed;
        }
        LOGGER.info("[Hotwire] {} armed again from {} is not what it loaded with, so it is not known", name, jar);
        return null;
    }
}
