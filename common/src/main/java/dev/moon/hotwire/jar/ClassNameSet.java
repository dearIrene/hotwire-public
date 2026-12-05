package dev.moon.hotwire.jar;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.NoSuchElementException;
import org.jspecify.annotations.Nullable;

public final class ClassNameSet extends AbstractSet<String> {
    public static final ClassNameSet EMPTY = new ClassNameSet(new byte[0], new int[0], new int[0], new int[0], 0);
    private static final int BLOCK = 16;

    private static final int MOST_BYTES = 1 << 28;

    private final byte[] bytes;

    private final int[] blocks;

    private final int[] hashes;
    private final int[] byHash;
    private final int size;

    private ClassNameSet(byte[] bytes, int[] blocks, int[] hashes, int[] byHash, int size) {
        this.bytes = bytes;
        this.blocks = blocks;
        this.hashes = hashes;
        this.byHash = byHash;
        this.size = size;
    }

    public static ClassNameSet of(Collection<String> names) {
        if (names instanceof ClassNameSet set) {
            return set;
        }
        String[] sorted = names.toArray(String[]::new);
        Arrays.sort(sorted);
        int count = 0;
        for (String name : sorted) {
            if (count == 0 || !name.equals(sorted[count - 1])) {
                sorted[count++] = name;
            }
        }
        if (count == 0) {
            return EMPTY;
        }
        byte[] out = new byte[64];
        int length = 0;
        int[] blocks = new int[(count + BLOCK - 1) / BLOCK];
        long[] keys = new long[count];
        byte[] before = new byte[0];
        for (int at = 0; at < count; at++) {
            byte[] name = sorted[at].getBytes(StandardCharsets.UTF_8);
            int shared = 0;
            if (at % BLOCK == 0) {
                blocks[at / BLOCK] = length;
            } else {
                int most = Math.min(before.length, name.length);
                while (shared < most && before[shared] == name[shared]) {
                    shared++;
                }
            }
            if (length + name.length - shared + 10 > out.length) {
                out = Arrays.copyOf(out, Math.max(out.length * 2, length + name.length + 10));
            }
            if (at % BLOCK != 0) {
                length = writeCount(out, length, shared);
            }
            length = writeCount(out, length, name.length - shared);
            System.arraycopy(name, shared, out, length, name.length - shared);
            length += name.length - shared;
            keys[at] = ((long) sorted[at].hashCode() << 32) | at;
            before = name;
        }
        Arrays.sort(keys);
        int[] hashes = new int[count];
        int[] byHash = new int[count];
        for (int at = 0; at < count; at++) {
            hashes[at] = (int) (keys[at] >> 32);
            byHash[at] = (int) keys[at];
        }
        return new ClassNameSet(Arrays.copyOf(out, length), blocks, hashes, byHash, count);
    }

    @Override
    public int size() {
        return this.size;
    }

    @Override
    public boolean contains(@Nullable Object name) {
        return name instanceof String text && this.indexOf(text) >= 0;
    }

    public int indexOf(String name) {
        int hash = name.hashCode();
        int low = 0;
        int high = this.size - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (this.hashes[middle] < hash) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        byte @Nullable [] wide = null;
        for (int at = low; at < this.size && this.hashes[at] == hash; at++) {
            if (wide == null && !isAscii(name)) {
                wide = name.getBytes(StandardCharsets.UTF_8);
            }
            if (this.isNameAt(this.byHash[at], name, wide)) {
                return this.byHash[at];
            }
        }
        return -1;
    }

    private boolean isNameAt(int index, String name, byte @Nullable [] wide) {
        int want = wide != null ? wide.length : name.length();
        int at = this.blocks[index / BLOCK];
        int matched = 0;
        int nameLength = 0;
        for (int entry = index - index % BLOCK; entry <= index; entry++) {
            int shared = 0;
            if (entry % BLOCK != 0) {
                shared = readCount(this.bytes, at);
                at += countBytes(shared);
            }
            int rest = readCount(this.bytes, at);
            at += countBytes(rest);
            if (shared <= matched) {
                matched = shared;
                while (matched - shared < rest && matched < want
                        && this.bytes[at + matched - shared] == byteOf(name, wide, matched)) {
                    matched++;
                }
            }
            nameLength = shared + rest;
            at += rest;
        }
        return matched == want && nameLength == want;
    }

    private static byte byteOf(String name, byte @Nullable [] wide, int at) {
        return wide != null ? wide[at] : (byte) name.charAt(at);
    }

    private static boolean isAscii(String name) {
        for (int at = 0; at < name.length(); at++) {
            if (name.charAt(at) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    public boolean hasSameNames(ClassNameSet other) {
        return this.size == other.size && Arrays.equals(this.bytes, other.bytes);
    }

    public int getHashInOrder(int at) {
        return this.hashes[at];
    }

    public int getPlaceInOrder(int at) {
        return this.byHash[at];
    }

    public int findPlace(String name) {
        boolean ascii = isAscii(name);
        int low = 0;
        int high = this.blocks.length - 1;

        int block = -1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            int compared;
            if (ascii) {
                int at = this.blocks[middle];
                int length = readCount(this.bytes, at);
                compared = compare(this.bytes, at + countBytes(length), length, name);
            } else {
                compared = new Names(middle * BLOCK).next().compareTo(name);
            }
            if (compared <= 0) {
                block = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        if (block < 0) {
            return 0;
        }
        Names names = new Names(block * BLOCK);
        int end = Math.min(this.size, (block + 1) * BLOCK);
        for (int at = block * BLOCK; at < end; at++) {
            int compared;
            if (ascii) {
                int length = names.nextBytes();
                compared = compare(names.name, 0, length, name);
            } else {
                compared = names.next().compareTo(name);
            }
            if (compared >= 0) {
                return at;
            }
        }
        return end;
    }

    public boolean hasNameStartingWith(String prefix) {
        int place = this.findPlace(prefix);
        return place < this.size && this.nameAt(place).startsWith(prefix);
    }

    private static int compare(byte[] bytes, int from, int length, String text) {
        int most = Math.min(length, text.length());
        for (int at = 0; at < most; at++) {
            int letter = bytes[from + at] & 0xFF;
            if (letter != text.charAt(at)) {
                return letter - text.charAt(at);
            }
        }
        return length - text.length();
    }

    public String nameAt(int index) {
        Names names = new Names(index - index % BLOCK);
        for (int at = index % BLOCK; at > 0; at--) {
            names.nextBytes();
        }
        return names.next();
    }

    public interface Walker {
        void accept(int place, byte[] name, int length);
    }

    public void walk(Walker walker) {
        Names names = new Names(0);
        for (int place = 0; place < this.size; place++) {
            int length = names.nextBytes();
            walker.accept(place, names.name, length);
        }
    }

    public static final class Prefix {
        private byte[] held = new byte[0];
        private String text = "";

        public String of(byte[] name, int length) {
            if (length != this.held.length || !Arrays.equals(name, 0, length, this.held, 0, length)) {
                this.held = Arrays.copyOf(name, length);
                this.text = new String(name, 0, length, StandardCharsets.UTF_8);
            }
            return this.text;
        }
    }

    public void writeTo(DataOutputStream out) throws IOException {
        out.writeInt(this.size);
        if (this.size == 0) {
            return;
        }
        out.writeInt(this.bytes.length);
        out.write(this.bytes);
        writeInts(out, this.blocks);
        writeInts(out, this.hashes);
        writeInts(out, this.byHash);
    }

    public static ClassNameSet readFrom(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size == 0) {
            return EMPTY;
        }
        int length = in.readInt();
        if (size < 0 || length < size || length > MOST_BYTES) {
            throw new IOException("a class name set of " + size + " names in " + length + " bytes");
        }
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        ClassNameSet set = new ClassNameSet(bytes, readInts(in, (size + BLOCK - 1) / BLOCK), readInts(in, size),
                readInts(in, size), size);
        if (!set.isWhole()) {
            throw new IOException("a class name set whose parts do not agree");
        }
        return set;
    }

    private boolean isWhole() {
        int at = 0;
        int before = 0;
        for (int index = 0; index < this.size; index++) {
            int shared = 0;
            if (index % BLOCK == 0) {
                if (this.blocks[index / BLOCK] != at) {
                    return false;
                }
            } else {
                shared = this.readCountWithin(at);
                if (shared < 0 || shared > before) {
                    return false;
                }
                at += countBytes(shared);
            }
            int rest = this.readCountWithin(at);
            if (rest < 0 || rest > this.bytes.length - at - countBytes(rest)) {
                return false;
            }
            at += countBytes(rest) + rest;
            before = shared + rest;
        }
        for (int place = 0; place < this.size; place++) {
            if ((place > 0 && this.hashes[place - 1] > this.hashes[place]) || this.byHash[place] < 0
                    || this.byHash[place] >= this.size) {
                return false;
            }
        }
        return at == this.bytes.length;
    }

    private int readCountWithin(int at) {
        int count = 0;
        for (int to = at; to < this.bytes.length && to - at < 4; to++) {
            byte b = this.bytes[to];
            count |= (b & 0x7F) << (7 * (to - at));
            if (b >= 0) {
                return countBytes(count) == to - at + 1 ? count : -1;
            }
        }
        return -1;
    }

    private static void writeInts(DataOutputStream out, int[] ints) throws IOException {
        ByteBuffer raw = ByteBuffer.allocate(ints.length * Integer.BYTES);
        raw.asIntBuffer().put(ints);
        out.write(raw.array());
    }

    private static int[] readInts(DataInputStream in, int count) throws IOException {
        byte[] raw = new byte[count * Integer.BYTES];
        in.readFully(raw);
        int[] ints = new int[count];
        ByteBuffer.wrap(raw).asIntBuffer().get(ints);
        return ints;
    }

    @Override
    public Iterator<String> iterator() {
        return new Names(0);
    }

    @Override
    public int hashCode() {
        int sum = 0;
        for (int hash : this.hashes) {
            sum += hash;
        }
        return sum;
    }

    private final class Names implements Iterator<String> {
        private int next;
        private int at;
        private byte[] name = new byte[96];

        private Names(int first) {
            this.next = first;
            this.at = first < ClassNameSet.this.size ? ClassNameSet.this.blocks[first / BLOCK] : 0;
        }

        @Override
        public boolean hasNext() {
            return this.next < ClassNameSet.this.size;
        }

        @Override
        public String next() {
            int length = this.nextBytes();
            return new String(this.name, 0, length, StandardCharsets.UTF_8);
        }

        private int nextBytes() {
            if (this.next >= ClassNameSet.this.size) {
                throw new NoSuchElementException();
            }
            byte[] from = ClassNameSet.this.bytes;
            int shared = 0;
            if (this.next % BLOCK != 0) {
                shared = readCount(from, this.at);
                this.at += countBytes(shared);
            }
            int rest = readCount(from, this.at);
            this.at += countBytes(rest);
            if (shared + rest > this.name.length) {
                this.name = Arrays.copyOf(this.name, Math.max(this.name.length * 2, shared + rest));
            }
            System.arraycopy(from, this.at, this.name, shared, rest);
            this.at += rest;
            this.next++;
            return shared + rest;
        }
    }

    private static int writeCount(byte[] out, int at, int count) {
        int left = count;
        int to = at;
        while (left >= 0x80) {
            out[to++] = (byte) (left | 0x80);
            left >>>= 7;
        }
        out[to++] = (byte) left;
        return to;
    }

    private static int readCount(byte[] from, int at) {
        int count = 0;
        int shift = 0;
        int to = at;
        while (true) {
            byte b = from[to++];
            count |= (b & 0x7F) << shift;
            if (b >= 0) {
                return count;
            }
            shift += 7;
        }
    }

    private static int countBytes(int count) {
        return count < 0x80 ? 1 : count < 0x4000 ? 2 : count < 0x20_0000 ? 3 : 4;
    }
}
