package dev.moon.hotwire.jar;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;

public final class CalledNames {
    public static final CalledNames UNKNOWN = new CalledNames(null, 0);

    private static final int BITS_PER_NAME = 10;
    private static final int HASHES = 7;
    private final long @Nullable [] bits;
    private final int hashes;

    private CalledNames(long @Nullable [] bits, int hashes) {
        this.bits = bits;
        this.hashes = hashes;
    }

    static CalledNames of(Hashes names) {
        long[] bits = new long[Math.max(1, (names.size() * BITS_PER_NAME + 63) / 64)];
        if (names.hasZero) {
            add(bits, 0);
        }
        for (int hash : names.table) {
            if (hash != 0) {
                add(bits, hash);
            }
        }
        return new CalledNames(bits, HASHES);
    }

    private static void add(long[] bits, int hash) {
        for (int at = 0; at < HASHES; at++) {
            long bit = indexOf(hash, at, bits.length);
            bits[(int) (bit >>> 6)] |= 1L << bit;
        }
    }

    static final class Hashes {
        private int[] table = new int[64];
        private int count;
        private boolean hasZero;

        void add(int hash) {
            if (hash == 0) {
                this.hasZero = true;
                return;
            }
            if ((this.count + 1) * 2 > this.table.length) {
                int[] was = this.table;
                this.table = new int[was.length * 2];
                this.count = 0;
                for (int held : was) {
                    if (held != 0) {
                        this.add(held);
                    }
                }
            }
            int mask = this.table.length - 1;
            for (int at = (hash ^ (hash >>> 16)) & mask; ; at = (at + 1) & mask) {
                if (this.table[at] == hash) {
                    return;
                }
                if (this.table[at] == 0) {
                    this.table[at] = hash;
                    this.count++;
                    return;
                }
            }
        }

        int size() {
            return this.count + (this.hasZero ? 1 : 0);
        }
    }

    public boolean canCall(String method) {
        return this.canContain(hash(method));
    }

    public boolean canCall(String owner, String method) {
        return this.canContain(hashOn(hash(owner), hash(method)));
    }

    private boolean canContain(int hash) {
        long[] filter = this.bits;
        if (filter == null) {
            return true;
        }
        for (int at = 0; at < this.hashes; at++) {
            long bit = indexOf(hash, at, filter.length);
            if ((filter[(int) (bit >>> 6)] & (1L << bit)) == 0) {
                return false;
            }
        }
        return true;
    }

    static int hash(String name) {
        CRC32 sum = new CRC32();
        for (int at = 0; at < name.length(); at++) {
            char letter = name.charAt(at);
            if (letter > 0 && letter < 0x80) {
                sum.update(letter);
            } else {
                if (letter < 0x800) {
                    sum.update(0xC0 | (letter >> 6));
                } else {
                    sum.update(0xE0 | (letter >> 12));
                    sum.update(0x80 | ((letter >> 6) & 0x3F));
                }
                sum.update(0x80 | (letter & 0x3F));
            }
        }
        return (int) sum.getValue();
    }

    static int hashOn(int owner, int method) {
        return owner * 0x9E3779B1 + method;
    }

    private static long indexOf(int hash, int at, int words) {
        long spread = (hash ^ (hash >>> 15)) * 0x9E3779B97F4A7C15L;
        int low = (int) (spread >>> 32);
        int high = (int) (spread >>> 8) | 1;
        return Integer.toUnsignedLong(low + at * high) % (words * 64L);
    }

    void writeTo(DataOutputStream out) throws IOException {
        long[] filter = this.bits;
        out.writeBoolean(filter != null);
        if (filter != null) {
            out.writeByte(this.hashes);
            out.writeInt(filter.length);
            for (long word : filter) {
                out.writeLong(word);
            }
        }
    }

    static CalledNames readFrom(DataInputStream in) throws IOException {
        if (!in.readBoolean()) {
            return UNKNOWN;
        }
        int hashes = in.readByte();
        int words = in.readInt();
        if (hashes <= 0 || words <= 0 || words > 1 << 24) {
            throw new IOException("a called-names filter of " + words + " words and " + hashes + " hashes");
        }
        long[] bits = new long[words];
        for (int at = 0; at < words; at++) {
            bits[at] = in.readLong();
        }
        return new CalledNames(bits, hashes);
    }
}
