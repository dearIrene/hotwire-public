package dev.moon.hotwire.jar;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

final class ConstantPool {
    static final int UTF8 = 1;
    static final int CLASS = 7;
    static final int STRING = 8;
    static final int FIELD = 9;
    static final int METHOD = 10;
    static final int INTERFACE_METHOD = 11;
    static final int NAME_AND_TYPE = 12;
    private static final byte[] NONE = {};

    private static final int MOST_MOD_ID = 64;

    private byte[] bytes = NONE;
    private int count;

    private int[] items = new int[256];

    private int[] looked = new int[256];
    private int read;

    boolean read(byte[] bytes) {
        if (bytes.length < 10 || readInt(bytes, 0) != 0xCAFEBABE) {
            return false;
        }
        int total = readShort(bytes, 8);
        if (this.items.length < total) {
            this.items = new int[Math.max(total, this.items.length * 2)];
            this.looked = new int[this.items.length];
        }
        int at = 10;
        for (int item = 1; item < total; item++) {
            if (at + 3 > bytes.length) {
                return false;
            }
            this.items[item] = at + 1;
            int size;
            switch (bytes[at]) {
                case UTF8 -> size = 3 + readShort(bytes, at + 1);
                case 3, 4, FIELD, METHOD, INTERFACE_METHOD, NAME_AND_TYPE, 17, 18 -> size = 5;
                case 5, 6 -> {
                    size = 9;
                    if (++item == total) {
                        return false;
                    }
                    this.items[item] = 0;
                }
                case CLASS, STRING, 16, 19, 20 -> size = 3;
                case 15 -> size = 4;
                default -> {
                    return false;
                }
            }
            at += size;
        }
        if (at > bytes.length) {
            return false;
        }
        this.bytes = bytes;
        this.count = total;
        if (++this.read == 0) {
            Arrays.fill(this.looked, 0);
            this.read = 1;
        }
        return true;
    }

    int getCount() {
        return this.count;
    }

    int getTag(int item) {
        return item <= 0 || item >= this.count || this.items[item] == 0 ? 0 : this.bytes[this.items[item] - 1];
    }

    int getReference(int item, int at) {
        if (item <= 0 || item >= this.count || this.items[item] == 0) {
            return 0;
        }
        int named = readShort(this.bytes, this.items[item] + at);
        return named < this.count ? named : 0;
    }

    boolean firstLook(int item) {
        if (this.looked[item] == this.read) {
            return false;
        }
        this.looked[item] = this.read;
        return true;
    }

    @Nullable String getText(int item) {
        if (this.getTag(item) != UTF8) {
            return null;
        }
        int at = this.items[item];
        int length = readShort(this.bytes, at);
        if (this.isAscii(item)) {
            return new String(this.bytes, at + 2, length, StandardCharsets.ISO_8859_1);
        }
        try {
            return new DataInputStream(new ByteArrayInputStream(this.bytes, at, 2 + length)).readUTF();
        } catch (IOException e) {
            return null;
        }
    }

    @Nullable String getClassName(int item) {
        return this.getTag(item) == CLASS ? this.getText(this.getReference(item, 0)) : null;
    }

    boolean isAscii(int item) {
        if (this.getTag(item) != UTF8) {
            return false;
        }
        int at = this.items[item];
        for (int end = at + 2 + readShort(this.bytes, at), to = at + 2; to < end; to++) {
            if (this.bytes[to] <= 0) {
                return false;
            }
        }
        return true;
    }

    long hashText(int item, long hash) {
        int at = this.items[item];
        long into = hash;
        for (int end = at + 2 + readShort(this.bytes, at), to = at + 2; to < end; to++) {
            into = CalledNames.hash(into, this.bytes[to] & 0xFF);
        }
        return into;
    }

    boolean isModIdShaped(int item) {
        if (this.getTag(item) != UTF8) {
            return false;
        }
        int at = this.items[item];
        int length = readShort(this.bytes, at);
        if (length < 2 || length > MOST_MOD_ID) {
            return false;
        }
        for (int to = 0; to < length; to++) {
            int letter = this.bytes[at + 2 + to];
            boolean fits = (letter >= 'a' && letter <= 'z')
                    || (to > 0 && ((letter >= '0' && letter <= '9') || letter == '_' || letter == '-'));
            if (!fits) {
                return false;
            }
        }
        return true;
    }

    private static int readShort(byte[] bytes, int at) {
        return ((bytes[at] & 0xFF) << 8) | (bytes[at + 1] & 0xFF);
    }

    private static int readInt(byte[] bytes, int at) {
        return (readShort(bytes, at) << 16) | readShort(bytes, at + 2);
    }
}
