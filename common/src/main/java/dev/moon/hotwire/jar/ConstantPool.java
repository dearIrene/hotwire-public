package dev.moon.hotwire.jar;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.zip.CRC32;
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

    private int end;
    private final CRC32 sum = new CRC32();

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
        if (at + 6 > bytes.length) {
            return false;
        }
        this.bytes = bytes;
        this.count = total;
        this.end = at;
        if (++this.read == 1 << 30) {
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

    boolean firstLook(int item, int as) {
        int before = this.looked[item] >>> 2 == this.read ? this.looked[item] : this.read << 2;
        this.looked[item] = before | as;
        return (before & as) == 0;
    }

    int getAccess() {
        return readShort(this.bytes, this.end);
    }

    @Nullable String getSuperName() {
        return this.getClassName(readShort(this.bytes, this.end + 4));
    }

    boolean startsWith(int item, byte[] text) {
        int at = this.items[item] + 2;
        return this.getTag(item) == UTF8 && readShort(this.bytes, at - 2) >= text.length
                && Arrays.equals(this.bytes, at, at + text.length, text, 0, text.length);
    }

    boolean holds(byte[] text) {
        for (int item = 1; item < this.count; item++) {
            if (this.getTag(item) == UTF8 && readShort(this.bytes, this.items[item]) == text.length
                    && this.startsWith(item, text)) {
                return true;
            }
        }
        return false;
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

    int hash(int item, int next) {
        this.sum.reset();
        this.sum.update(this.bytes, this.items[item] + 2, readShort(this.bytes, this.items[item]));
        if (next != 0) {
            this.sum.update(this.bytes, this.items[next] + 2, readShort(this.bytes, this.items[next]));
        }
        return (int) this.sum.getValue();
    }

    void forEachNamed(Consumer<String> named) {
        for (int item = 1; item < this.count; item++) {
            int tag = this.getTag(item);
            if (tag == CLASS) {
                String name = this.getClassName(item);
                if (name != null) {
                    named.accept(name);
                }
            } else if (tag == UTF8) {
                this.readTypes(item, named);
            }
        }
    }

    private void readTypes(int item, Consumer<String> named) {
        int from = this.items[item] + 2;
        String text = readShort(this.bytes, from - 2) < 3 || "(L[<".indexOf(this.bytes[from]) < 0 ? null
                : this.getText(item);
        int start = 0;
        for (int at = 0; text != null && at < text.length(); at++) {
            char letter = text.charAt(at);
            if (start == 0) {
                start = letter == 'L' ? at + 1 : 0;
            } else if (letter == ';' || letter == '<') {
                named.accept(text.substring(start, at));
                start = 0;
            } else if (letter == ':') {
                start = 0;
            }
        }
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
