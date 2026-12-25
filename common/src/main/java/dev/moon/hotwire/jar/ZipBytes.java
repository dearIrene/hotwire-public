package dev.moon.hotwire.jar;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ZipBytes {
    private static final Logger LOGGER = LoggerFactory.getLogger(ZipBytes.class);
    private static final int END_OF_DIRECTORY = 0x06054b50;
    private static final int DIRECTORY_ENTRY = 0x02014b50;
    private static final int LOCAL_HEADER = 0x04034b50;
    private static final int STORED = 0;
    private static final int DEFLATED = 8;

    public static final int MOST_ENTRY_BYTES = 256 * 1024 * 1024;
    public static final long MOST_SCAN_BYTES = 1L << 30;

    private final ByteBuffer bytes;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    private record Entry(int method, int compressedSize, int size, int localHeader) {
    }

    static final class Zip64Exception extends ZipException {
        private static final long serialVersionUID = 1L;

        Zip64Exception(String message) {
            super(message);
        }
    }

    public ZipBytes(byte[] zip) throws IOException {
        this.bytes = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN);
        try {
            this.readDirectory(zip);
        } catch (IndexOutOfBoundsException e) {
            throw outside("the directory", e);
        }
    }

    private static ZipException outside(String what, IndexOutOfBoundsException e) {
        ZipException told = new ZipException(what + " points outside the file");
        told.initCause(e);
        return told;
    }

    private void readDirectory(byte[] zip) throws ZipException {
        int end = this.findEndOfDirectory();
        int count = Short.toUnsignedInt(this.bytes.getShort(end + 10));
        long directorySize = Integer.toUnsignedLong(this.bytes.getInt(end + 12));
        long directoryStart = Integer.toUnsignedLong(this.bytes.getInt(end + 16));
        if (count == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryStart == 0xFFFFFFFFL) {
            throw new Zip64Exception("ZIP64 archives are not read in memory");
        }
        int at = (int) directoryStart;
        for (int i = 0; i < count; i++) {
            if (this.bytes.getInt(at) != DIRECTORY_ENTRY) {
                throw new ZipException("broken central directory at " + at);
            }
            int method = Short.toUnsignedInt(this.bytes.getShort(at + 10));
            long compressed = Integer.toUnsignedLong(this.bytes.getInt(at + 20));
            long size = Integer.toUnsignedLong(this.bytes.getInt(at + 24));
            int nameLength = Short.toUnsignedInt(this.bytes.getShort(at + 28));
            int extraLength = Short.toUnsignedInt(this.bytes.getShort(at + 30));
            int commentLength = Short.toUnsignedInt(this.bytes.getShort(at + 32));
            long local = Integer.toUnsignedLong(this.bytes.getInt(at + 42));
            if (compressed == 0xFFFFFFFFL || size == 0xFFFFFFFFL || local == 0xFFFFFFFFL) {
                throw new Zip64Exception("ZIP64 entries are not read in memory");
            }
            String name = new String(zip, at + 46, nameLength, StandardCharsets.UTF_8);

            this.entries.put(name, new Entry(method, (int) compressed, (int) size, (int) local));
            at += 46 + nameLength + extraLength + commentLength;
        }
    }

    public static long findDirectoryCrc(Path jar) throws IOException {
        try (FileChannel file = FileChannel.open(jar, StandardOpenOption.READ)) {
            long size = file.size();

            ByteBuffer tail = ByteBuffer.allocate((int) Math.min(size, 22)).order(ByteOrder.LITTLE_ENDIAN);
            readWhole(file, tail, size - tail.capacity());
            int end = 0;
            if (tail.capacity() < 22 || tail.getInt(0) != END_OF_DIRECTORY) {
                tail = ByteBuffer.allocate((int) Math.min(size, 22 + 0xFFFF)).order(ByteOrder.LITTLE_ENDIAN);
                readWhole(file, tail, size - tail.capacity());
                end = tail.capacity() - 22;
                while (end >= 0 && tail.getInt(end) != END_OF_DIRECTORY) {
                    end--;
                }
                if (end < 0) {
                    throw new ZipException("no end of central directory");
                }
            }
            long directorySize = Integer.toUnsignedLong(tail.getInt(end + 12));
            long directoryStart = Integer.toUnsignedLong(tail.getInt(end + 16));
            if (directorySize == 0xFFFFFFFFL || directoryStart == 0xFFFFFFFFL
                    || directoryStart + directorySize > size) {
                throw new Zip64Exception("ZIP64 archives are not read here");
            }
            CRC32C crc = new CRC32C();
            ByteBuffer piece = ByteBuffer.allocate((int) Math.min(directorySize, 1 << 16));
            for (long at = 0; at < directorySize; at += piece.limit()) {
                piece.clear().limit((int) Math.min(piece.capacity(), directorySize - at));
                readWhole(file, piece, directoryStart + at);
                crc.update(piece.flip());
            }
            return crc.getValue();
        }
    }

    public static Set<String> findChangedEntries(Path one, Path other, String folder) throws IOException {
        Map<String, Long> first = listEntries(one, folder);
        Map<String, Long> second = listEntries(other, folder);
        Set<String> changed = new TreeSet<>(first.keySet());
        changed.addAll(second.keySet());
        changed.removeIf(name -> Objects.equals(first.get(name), second.get(name)));
        return changed;
    }

    private static Map<String, Long> listEntries(Path jar, String folder) throws IOException {
        Map<String, Long> found = new HashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().filter(entry -> !entry.isDirectory() && entry.getName().startsWith(folder))
                    .forEach(entry -> found.put(entry.getName(), entry.getCrc() << 32 ^ entry.getSize()));
        }
        return found;
    }

    private static void readWhole(FileChannel file, ByteBuffer into, long from) throws IOException {
        while (into.hasRemaining()) {
            if (file.read(into, from + into.position()) < 0) {
                throw new ZipException("the file ends early");
            }
        }
    }

    public static byte[] readEntry(InputStream in) throws IOException {
        return readEntry(in, -1);
    }

    public static byte[] readEntry(InputStream in, long size) throws IOException {
        byte[] bytes = readUpTo(in, size, MOST_ENTRY_BYTES);
        if (bytes.length > MOST_ENTRY_BYTES) {
            throw new ZipException("an entry of over " + MOST_ENTRY_BYTES / (1024 * 1024) + " MB");
        }
        return bytes;
    }

    static byte[] readUpTo(InputStream in, long given, int most) throws IOException {
        long size = given < 0 ? in.available() : given;
        if (size <= 1 || size > most) {
            return in.readNBytes(most + 1);
        }
        byte[] read = new byte[(int) size];
        int got = in.readNBytes(read, 0, read.length);
        if (got < read.length) {
            return Arrays.copyOf(read, got);
        }
        int next = in.read();
        if (next < 0) {
            return read;
        }
        byte[] rest = in.readNBytes(most - got);
        byte[] all = Arrays.copyOf(read, got + 1 + rest.length);
        all[got] = (byte) next;
        System.arraycopy(rest, 0, all, got + 1, rest.length);
        return all;
    }

    public Set<String> getNames() {
        return this.entries.keySet();
    }

    long getSize(String name) {
        Entry entry = this.entries.get(name);
        return entry == null ? -1 : entry.size();
    }

    public byte @Nullable [] read(String name) throws IOException {
        return this.read(name, new ZipBudget());
    }

    public byte @Nullable [] read(String name, ZipBudget budget) throws IOException {
        return this.readPassing(name, budget, null);
    }

    byte @Nullable [] readPassing(String name, ZipBudget budget, @Nullable Scratch scratch) throws IOException {
        try {
            return this.read(name, budget, scratch);
        } catch (IndexOutOfBoundsException e) {
            throw outside(name, e);
        }
    }

    private byte @Nullable [] read(String name, ZipBudget budget, @Nullable Scratch scratch) throws IOException {
        Entry entry = this.entries.get(name);
        if (entry == null) {
            return null;
        }
        int local = entry.localHeader();
        if (this.bytes.getInt(local) != LOCAL_HEADER) {
            throw new ZipException("broken local header for " + name);
        }
        int start = local + 30 + Short.toUnsignedInt(this.bytes.getShort(local + 26))
                + Short.toUnsignedInt(this.bytes.getShort(local + 28));
        if (entry.size() < 0 || entry.size() > MOST_ENTRY_BYTES) {
            throw new ZipException(name + " says it is " + Integer.toUnsignedLong(entry.size()) + " bytes");
        }
        budget.count(entry.size());
        int size = entry.size();
        byte[] out = scratch == null ? new byte[size] : scratch.take(size);
        if (entry.method() == STORED) {
            this.bytes.get(start, out, 0, size);
            return out;
        }
        if (entry.method() != DEFLATED) {
            throw new ZipException(name + " uses compression method " + entry.method());
        }
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(this.bytes.array(), start, entry.compressedSize());
            int read = 0;
            while (read < size && !inflater.finished()) {
                int n = inflater.inflate(out, read, size - read);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new ZipException(name + " ends early");
                }
                read += n;
            }

            if (read < size) {
                throw new ZipException(name + " ends early");
            }
            return out;
        } catch (DataFormatException e) {
            throw new ZipException(name + " is not valid deflate data: " + e.getMessage());
        } finally {
            inflater.end();
        }
    }

    private int findEndOfDirectory() throws ZipException {
        int limit = Math.max(0, this.bytes.capacity() - 22 - 0xFFFF);
        for (int at = this.bytes.capacity() - 22; at >= limit; at--) {
            if (this.bytes.getInt(at) == END_OF_DIRECTORY) {
                return at;
            }
        }
        throw new ZipException("no end of central directory");
    }

    public static boolean shipsShaders(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream().anyMatch(entry -> entry.getName().startsWith("assets/")
                    && entry.getName().contains("/shaders/"));
        } catch (IOException e) {
            return true;
        }
    }

    public static boolean shipsAssets(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream().anyMatch(entry -> entry.getName().startsWith("assets/"));
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not be read for assets; resources reload to be safe", jar, e);
            return true;
        }
    }
}
