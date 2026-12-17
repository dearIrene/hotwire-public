package dev.moon.hotwire.modrinth;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

final class JarDelta {
    static final long SMALLEST_JAR = 1L << 20;

    static final long SMALLEST_RUN = 256L << 10;

    private static final int MOST_RUNS = 6;

    private static final int LARGEST_END = 66_000;
    private static final int END_SIZE = 22;
    private static final int LISTED_SIZE = 46;
    private static final int HEADER_SIZE = 30;
    private static final int DESCRIPTOR_SIZE = 16;

    private static final int MOVE_SIZE = 256 << 10;

    private static final int SINGLE_SIZE = 64 << 10;
    private static final int HEADER_MAGIC = 0x04034b50;
    private static final int LISTED_MAGIC = 0x02014b50;
    private static final int DESCRIPTOR_MAGIC = 0x08074b50;
    private static final int FLAG_ENCRYPTED = 1;
    private static final int FLAG_DESCRIPTOR = 8;

    private JarDelta() {
    }

    @SuppressWarnings("ArrayRecordComponent")
    record Entry(String name, int flags, int method, int time, int date, long crc, long compressedSize, long size,
            long headerAt, byte[] extra, boolean localIsListed) {
        boolean isSameAs(Entry other) {
            return this.crc == other.crc && this.compressedSize == other.compressedSize && this.size == other.size
                    && this.method == other.method;
        }
    }

    @SuppressWarnings("ArrayRecordComponent")
    record Hole(long from, long to, Entry entry, long oldHeaderAt, byte[] localExtra, byte @Nullable [] made) {
    }

    static int findTailSize(List<Entry> oldEntries, long size) {
        long listed = END_SIZE;
        for (Entry entry : oldEntries) {
            listed += LISTED_SIZE + entry.name().length() + entry.extra().length;
        }
        return (int) Math.min(size, Math.max(4096, listed * 11 / 10 + 1024));
    }

    static @Nullable List<Entry> readEntries(FileChannel jar) throws IOException {
        long size = jar.size();
        int length = (int) Math.min(size, LARGEST_END);
        byte[] tail = read(jar, size - length, length);
        java.util.OptionalLong found = findListedAt(tail);
        if (found.isEmpty() || found.getAsLong() >= size) {
            return null;
        }
        long listedAt = found.getAsLong();
        if (listedAt < size - length) {
            if (size - listedAt > LARGEST_LISTED) {
                return null;
            }
            tail = read(jar, listedAt, (int) (size - listedAt));
        }
        List<Entry> entries = parseEntries(tail, size);
        if (entries == null) {
            return null;
        }

        List<Entry> marked = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            if (entry.extra().length > 0 && entry.headerAt() + HEADER_SIZE <= size) {
                byte[] header = read(jar, entry.headerAt(), HEADER_SIZE);
                int nameLength = readShort(header, 26);
                int extraLength = readShort(header, 28);
                if (readInt(header, 0) == (HEADER_MAGIC & 0xFFFFFFFFL) && extraLength == entry.extra().length
                        && entry.headerAt() + HEADER_SIZE + nameLength + extraLength <= size
                        && java.util.Arrays.equals(read(jar, entry.headerAt() + HEADER_SIZE + nameLength, extraLength),
                        entry.extra())) {
                    entry = new Entry(entry.name(), entry.flags(), entry.method(), entry.time(), entry.date(),
                            entry.crc(), entry.compressedSize(), entry.size(), entry.headerAt(), entry.extra(), true);
                }
            }
            marked.add(entry);
        }
        return marked;
    }

    private static final byte[] NO_EXTRA = new byte[0];

    static byte[] read(FileChannel file, long at, int length) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(length);
        int read;
        do {
            read = file.read(bytes, at + bytes.position());
        } while (read > 0 && bytes.hasRemaining());
        return bytes.array();
    }

    static java.util.OptionalLong findListedAt(byte[] tail) {
        java.util.OptionalInt found = findEnd(tail);
        if (found.isEmpty()) {
            return java.util.OptionalLong.empty();
        }
        int end = found.getAsInt();
        if (readShort(tail, end + 10) == 0xFFFF || readInt(tail, end + 12) == 0xFFFFFFFFL
                || readInt(tail, end + 16) == 0xFFFFFFFFL) {
            return java.util.OptionalLong.empty();
        }
        return java.util.OptionalLong.of(readInt(tail, end + 16));
    }

    private static java.util.OptionalInt findEnd(byte[] tail) {
        for (int at = tail.length - END_SIZE; at >= 0; at--) {
            if (readInt(tail, at) == 0x06054b50L && at + END_SIZE + readShort(tail, at + 20) == tail.length) {
                return java.util.OptionalInt.of(at);
            }
        }
        return java.util.OptionalInt.empty();
    }

    static final long LARGEST_LISTED = 16L << 20;

    static @Nullable List<Entry> parseEntries(byte[] tail, long size) {
        try {
            return parseEntriesUnchecked(tail, size);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static @Nullable List<Entry> parseEntriesUnchecked(byte[] tail, long size) {
        java.util.OptionalLong found = findListedAt(tail);
        long tailAt = size - tail.length;
        if (found.isEmpty()) {
            return null;
        }
        int end = findEnd(tail).orElseThrow();
        long listedAt = found.getAsLong();
        if (listedAt < tailAt || listedAt + readInt(tail, end + 12) > size) {
            return null;
        }
        int count = readShort(tail, end + 10);
        int at = (int) (listedAt - tailAt);
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (at + LISTED_SIZE > tail.length || readInt(tail, at) != (LISTED_MAGIC & 0xFFFFFFFFL)) {
                return null;
            }
            int nameLength = readShort(tail, at + 28);
            int flags = readShort(tail, at + 8);
            if ((flags & FLAG_ENCRYPTED) != 0 || at + LISTED_SIZE + nameLength > tail.length) {
                return null;
            }
            int extraLength = readShort(tail, at + 30);
            if (at + LISTED_SIZE + nameLength + extraLength > tail.length) {
                return null;
            }
            byte[] extra = java.util.Arrays.copyOfRange(tail, at + LISTED_SIZE + nameLength,
                    at + LISTED_SIZE + nameLength + extraLength);
            entries.add(new Entry(new String(tail, at + LISTED_SIZE, nameLength, StandardCharsets.ISO_8859_1), flags,
                    readShort(tail, at + 10), readShort(tail, at + 12), readShort(tail, at + 14),
                    readInt(tail, at + 16), readInt(tail, at + 20), readInt(tail, at + 24), readInt(tail, at + 42),
                    extra, false));
            at += LISTED_SIZE + nameLength + readShort(tail, at + 30) + readShort(tail, at + 32);
        }

        if (listedAt + readInt(tail, end + 12) != tailAt + end || entries.isEmpty()) {
            return null;
        }
        entries.sort(Comparator.comparingLong(Entry::headerAt));

        if (entries.getLast().headerAt() + HEADER_SIZE > listedAt) {
            return null;
        }
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Entry entry : entries) {
            if (!names.add(entry.name())) {
                return null;
            }
        }
        return entries.getFirst().headerAt() == 0 ? entries : null;
    }

    static List<Hole> findHoles(List<Entry> oldEntries, List<Entry> entries, long listedAt, long size,
            long fetchedFrom, FileChannel oldJar, List<byte[][]> swaps) throws IOException {
        Map<String, Entry> byName = new HashMap<>();
        oldEntries.forEach(entry -> byName.put(entry.name(), entry));
        List<Hole> holes = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            Entry old = byName.get(entry.name());
            long next = i + 1 < entries.size() ? entries.get(i + 1).headerAt() : listedAt;
            long descriptor = (entry.flags() & FLAG_DESCRIPTOR) != 0 ? DESCRIPTOR_SIZE : 0;

            long room = next - entry.headerAt() - HEADER_SIZE - entry.name().length() - entry.compressedSize()
                    - descriptor;
            byte[] localExtra = room == 0 ? NO_EXTRA : room == entry.extra().length && old != null
                    && old.localIsListed() ? entry.extra() : null;

            if (old != null && old.isSameAs(entry) && localExtra != null) {
                holes.add(new Hole(entry.headerAt(), next, entry, old.headerAt(), localExtra, null));
            } else if (old != null && localExtra != null && next <= fetchedFrom) {
                byte[] made = rebuild(oldJar, old, entry, swaps);
                if (made != null) {
                    holes.add(new Hole(entry.headerAt(), next, entry, old.headerAt(), localExtra, made));
                }
            }
        }
        List<long[]> ranges = findRanges(holes, size);
        long fetched = 0;
        for (long[] range : ranges) {
            fetched += range[1] - range[0];
        }
        if (size - fetched < SMALLEST_RUN) {
            return List.of();
        }
        List<Hole> copied = new ArrayList<>();
        for (Hole hole : holes) {
            boolean asked = false;
            for (long[] range : ranges) {
                asked |= hole.from() < range[1] && hole.to() > range[0];
            }
            if (!asked) {
                copied.add(hole);
            }
        }
        return copied;
    }

    static List<long[]> findRanges(List<Hole> holes, long size) {
        List<long[]> runs = new ArrayList<>();
        for (Hole hole : holes) {
            if (!runs.isEmpty() && runs.getLast()[1] == hole.from()) {
                runs.getLast()[1] = hole.to();
            } else {
                runs.add(new long[] {hole.from(), hole.to()});
            }
        }
        runs.removeIf(run -> run[1] - run[0] < SMALLEST_RUN);
        runs.sort(Comparator.comparingLong(run -> run[0] - run[1]));
        int most = (int) Math.max(MOST_RUNS, size >> 20);
        List<long[]> longest = new ArrayList<>(runs.subList(0, Math.min(most, runs.size())));
        longest.sort(Comparator.comparingLong(run -> run[0]));
        List<long[]> ranges = new ArrayList<>();
        long at = 0;
        for (long[] run : longest) {
            if (run[0] > at) {
                ranges.add(new long[] {at, run[0]});
            }
            at = run[1];
        }
        if (at < size) {
            ranges.add(new long[] {at, size});
        }
        return ranges;
    }

    static List<Hole> copy(FileChannel old, FileChannel part, List<Hole> holes) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE + 0x20000 + DESCRIPTOR_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        byte[] moving = new byte[MOVE_SIZE];
        ByteBuffer single = ByteBuffer.allocate(SINGLE_SIZE);
        List<Hole> filled = new ArrayList<>(holes.size());
        List<Hole> run = new ArrayList<>();
        for (Hole hole : holes) {
            boolean plain = hole.made() == null && hole.to() - hole.from() <= MOVE_SIZE;
            boolean joins = plain && !run.isEmpty() && hole.from() == run.getLast().to()
                    && hole.oldHeaderAt() - run.getFirst().oldHeaderAt() == hole.from() - run.getFirst().from()
                    && hole.to() - run.getFirst().from() <= MOVE_SIZE;

            if (!joins) {
                copyRun(old, part, run, moving, header, single, filled);
            }
            if (plain) {
                run.add(hole);
            } else {
                copyOne(old, part, hole, header, single, filled);
            }
        }
        copyRun(old, part, run, moving, header, single, filled);
        return filled;
    }

    private static void copyRun(FileChannel old, FileChannel part, List<Hole> run, byte[] moving, ByteBuffer header,
            ByteBuffer single, List<Hole> filled) throws IOException {
        if (run.isEmpty()) {
            return;
        }
        long at = run.getFirst().from();
        int got = readFully(old, run.getFirst().oldHeaderAt(), moving, (int) (run.getLast().to() - at));
        int start = 0;
        for (int i = 0; i < run.size(); i++) {
            Hole hole = run.get(i);
            if (hole.to() - at <= got && isAsMade(moving, (int) (hole.from() - at), hole, header)) {
                continue;
            }
            writeStretch(part, run, start, i, moving, at, filled);
            copyOne(old, part, hole, header, single, filled);
            start = i + 1;
        }
        writeStretch(part, run, start, run.size(), moving, at, filled);
        run.clear();
    }

    private static void writeStretch(FileChannel part, List<Hole> run, int start, int end, byte[] moving, long at,
            List<Hole> filled) throws IOException {
        if (start < end) {
            long from = run.get(start).from();
            write(part, ByteBuffer.wrap(moving, (int) (from - at), (int) (run.get(end - 1).to() - from)), from);
            filled.addAll(run.subList(start, end));
        }
    }

    private static boolean isAsMade(byte[] moving, int offset, Hole hole, ByteBuffer header) {
        if (readInt(moving, offset) != (HEADER_MAGIC & 0xFFFFFFFFL)) {
            return false;
        }
        int span = makeHeader(header, hole, readShort(moving, offset + 4));
        Entry entry = hole.entry();
        boolean described = (entry.flags() & FLAG_DESCRIPTOR) != 0;
        if (hole.to() - hole.from() != span + entry.compressedSize() + (described ? DESCRIPTOR_SIZE : 0)
                || !ByteBuffer.wrap(moving, offset, span).equals(header)) {
            return false;
        }
        int after = (int) (offset + span + entry.compressedSize());
        return !described || (readInt(moving, after) == (DESCRIPTOR_MAGIC & 0xFFFFFFFFL)
                && readInt(moving, after + 4) == entry.crc() && readInt(moving, after + 8) == entry.compressedSize()
                && readInt(moving, after + 12) == entry.size());
    }

    private static void copyOne(FileChannel old, FileChannel part, Hole hole, ByteBuffer header, ByteBuffer single,
            List<Hole> filled) throws IOException {
        byte[] oldHeader = read(old, hole.oldHeaderAt(), HEADER_SIZE);
        if (readInt(oldHeader, 0) != (HEADER_MAGIC & 0xFFFFFFFFL)) {
            return;
        }
        Entry entry = hole.entry();
        int span = makeHeader(header, hole, readShort(oldHeader, 4));
        write(part, header, entry.headerAt());
        long at = entry.headerAt() + span;
        if (hole.made() != null) {
            write(part, ByteBuffer.wrap(hole.made()), at);
        } else if (!copyData(old, hole.oldHeaderAt() + HEADER_SIZE + readShort(oldHeader, 26)
                + readShort(oldHeader, 28), part, at, entry.compressedSize(), single)) {
            return;
        }
        if ((entry.flags() & FLAG_DESCRIPTOR) != 0) {
            write(part, ByteBuffer.wrap(makeDescriptor(entry)), at + entry.compressedSize());
        }
        filled.add(hole);
    }

    private static int makeHeader(ByteBuffer header, Hole hole, int version) {
        Entry entry = hole.entry();
        byte[] name = entry.name().getBytes(StandardCharsets.ISO_8859_1);
        boolean described = (entry.flags() & FLAG_DESCRIPTOR) != 0;
        header.clear();
        header.putInt(HEADER_MAGIC).putShort((short) version).putShort((short) entry.flags())
                .putShort((short) entry.method()).putShort((short) entry.time()).putShort((short) entry.date())
                .putInt(described ? 0 : (int) entry.crc()).putInt(described ? 0 : (int) entry.compressedSize())
                .putInt(described ? 0 : (int) entry.size()).putShort((short) name.length)
                .putShort((short) hole.localExtra().length).put(name).put(hole.localExtra()).flip();
        return header.remaining();
    }

    private static int readFully(FileChannel old, long at, byte[] moving, int length) {
        ByteBuffer into = ByteBuffer.wrap(moving, 0, length);
        try {
            while (into.hasRemaining()) {
                if (old.read(into, at + into.position()) <= 0) {
                    break;
                }
            }
        } catch (IOException e) {
        }
        return into.position();
    }

    private static byte[] makeDescriptor(Entry entry) {
        return ByteBuffer.allocate(DESCRIPTOR_SIZE).order(ByteOrder.LITTLE_ENDIAN).putInt(DESCRIPTOR_MAGIC)
                .putInt((int) entry.crc()).putInt((int) entry.compressedSize()).putInt((int) entry.size()).array();
    }

    static void write(FileChannel part, ByteBuffer buffer, long at) throws IOException {
        while (buffer.hasRemaining()) {
            at += part.write(buffer, at);
        }
    }

    private static boolean copyData(FileChannel old, long from, FileChannel part, long at, long length,
            ByteBuffer moving) {
        long done = 0;
        try {
            while (done < length) {
                moving.clear().limit((int) Math.min(moving.capacity(), length - done));
                int read = old.read(moving, from + done);
                if (read <= 0) {
                    return false;
                }
                moving.flip();
                write(part, moving, at + done);
                done += read;
            }
        } catch (IOException e) {
            return false;
        }
        return true;
    }

    private static int readShort(byte[] bytes, int at) {
        return (bytes[at] & 255) | (bytes[at + 1] & 255) << 8;
    }

    private static long readInt(byte[] bytes, int at) {
        return readShort(bytes, at) | ((long) readShort(bytes, at + 2)) << 16;
    }

    private static final int MOST_MADE = 64 << 10;

    static List<byte[][]> findSwaps(@Nullable String oldVersion, @Nullable String newVersion, String oldFile,
            String newFile) {
        List<String[]> found = new ArrayList<>();
        for (String a : findVariants(oldVersion)) {
            for (String b : findVariants(newVersion)) {
                found.add(new String[] {a, b});
            }
        }
        String a = oldFile.endsWith(".jar") ? oldFile.substring(0, oldFile.length() - 4) : oldFile;
        String b = newFile.endsWith(".jar") ? newFile.substring(0, newFile.length() - 4) : newFile;
        int head = 0;
        while (head < a.length() && head < b.length() && a.charAt(head) == b.charAt(head)) {
            head++;
        }
        int tail = 0;
        while (tail < a.length() - head && tail < b.length() - head
                && a.charAt(a.length() - 1 - tail) == b.charAt(b.length() - 1 - tail)) {
            tail++;
        }

        while (head > 0 && "-_ ".indexOf(a.charAt(head - 1)) < 0) {
            head--;
        }
        while (tail > 0 && "-_+ ".indexOf(a.charAt(a.length() - tail)) < 0) {
            tail--;
        }
        if (head < a.length() - tail && head < b.length() - tail) {
            for (String x : findVariants(a.substring(head, a.length() - tail))) {
                for (String y : findVariants(b.substring(head, b.length() - tail))) {
                    found.add(new String[] {x, y});
                }
            }
        }
        List<byte[][]> swaps = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        found.sort(Comparator.comparingInt((String[] pair) -> -pair[0].length()));
        for (String[] pair : found) {
            if (!pair[0].equals(pair[1]) && seen.add(pair[0] + "\u0000" + pair[1])) {
                swaps.add(new byte[][] {pair[0].getBytes(StandardCharsets.UTF_8),
                        pair[1].getBytes(StandardCharsets.UTF_8)});
            }
        }
        return swaps;
    }

    private static List<String> findVariants(@Nullable String version) {
        List<String> out = new ArrayList<>();
        if (version == null || version.length() < 3) {
            return out;
        }
        out.add(version);
        for (String cut : new String[] {"+", "-mc", "-fabric", "-neoforge", "-forge", "_mc"}) {
            int at = version.indexOf(cut);
            if (at >= 3) {
                out.add(version.substring(0, at));
            }
        }
        java.util.regex.Matcher numbers = java.util.regex.Pattern.compile("v?(\\d+(?:\\.\\d+)+)").matcher(version);
        if (numbers.lookingAt() && numbers.group(1).length() >= 3) {
            out.add(numbers.group(1));
        }
        return out.stream().distinct().toList();
    }

    static byte @Nullable [] rebuild(FileChannel oldJar, Entry old, Entry entry, List<byte[][]> swaps)
            throws IOException {
        if (swaps.isEmpty() || entry.size() > MOST_MADE || entry.compressedSize() > MOST_MADE
                || old.size() > MOST_MADE || old.compressedSize() > MOST_MADE || (entry.flags() & 1) != 0
                || (old.flags() & 1) != 0 || (entry.method() != 0 && entry.method() != 8)
                || (old.method() != 0 && old.method() != 8)) {
            return null;
        }

        long grown = entry.size() - old.size();
        boolean reachable = false;
        for (byte[][] swap : swaps) {
            long step = (long) swap[1].length - swap[0].length;
            reachable |= step == 0 ? grown == 0 : grown % step == 0 && grown / step >= 1;
        }
        if (!reachable) {
            return null;
        }
        byte[] header = read(oldJar, old.headerAt(), HEADER_SIZE);
        if (readInt(header, 0) != (HEADER_MAGIC & 0xFFFFFFFFL)) {
            return null;
        }
        long dataAt = old.headerAt() + HEADER_SIZE + readShort(header, 26) + readShort(header, 28);
        byte[] data = read(oldJar, dataAt, (int) old.compressedSize());
        byte[] text = old.method() == 0 ? data : unpack(data, (int) old.size());
        if (text == null) {
            return null;
        }
        for (byte[][] swap : swaps) {
            byte[] made = replaceAll(text, swap[0], swap[1]);
            if (made == null || made.length != entry.size()) {
                continue;
            }
            CRC32 crc = new CRC32();
            crc.update(made);
            if (crc.getValue() != entry.crc()) {
                continue;
            }
            if (entry.method() == 0) {
                return made.length == entry.compressedSize() ? made : null;
            }

            java.util.OptionalInt proven = old.method() == 0 ? java.util.OptionalInt.empty() : findLevel(text, data);
            if (proven.isEmpty()) {
                return null;
            }
            byte[] packed = pack(made, proven.getAsInt());
            return packed.length == entry.compressedSize() ? packed : null;
        }
        return null;
    }

    private static java.util.OptionalInt findLevel(byte[] text, byte[] data) {
        for (int level : new int[] {9, 6, 8, 7, 5, 4, 3, 2, 1}) {
            if (java.util.Arrays.equals(pack(text, level), data)) {
                return java.util.OptionalInt.of(level);
            }
        }
        return java.util.OptionalInt.empty();
    }

    private static byte @Nullable [] unpack(byte[] data, int size) {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(data);
            byte[] out = new byte[size];
            int got = 0;
            while (got < size && !inflater.finished()) {
                int n = inflater.inflate(out, got, size - got);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                got += n;
            }
            return got == size ? out : null;
        } catch (DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
    }

    private static byte[] pack(byte[] data, int level) {
        Deflater deflater = new Deflater(level, true);
        try {
            deflater.setInput(data);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 2 + 64);
            byte[] chunk = new byte[8192];
            while (!deflater.finished()) {
                out.write(chunk, 0, deflater.deflate(chunk));
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte @Nullable [] replaceAll(byte[] text, byte[] from, byte[] to) {
        ByteArrayOutputStream out = null;
        int last = 0;
        for (int i = 0; i + from.length <= text.length; ) {
            if (java.util.Arrays.equals(text, i, i + from.length, from, 0, from.length)) {
                if (out == null) {
                    out = new ByteArrayOutputStream(text.length + 64);
                }
                out.write(text, last, i - last);
                out.write(to, 0, to.length);
                i += from.length;
                last = i;
            } else {
                i++;
            }
        }
        if (out == null) {
            return null;
        }
        out.write(text, last, text.length - last);
        return out.toByteArray();
    }
}
