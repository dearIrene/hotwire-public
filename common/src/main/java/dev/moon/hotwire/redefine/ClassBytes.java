package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.PoolStarts;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

public final class ClassBytes {
    private static final ThreadLocal<int[]> STEPS = new ThreadLocal<>();

    public static final int ASKS = 1;
    public static final int LOOKS = 2;
    public static final int LIST_ASKS = 4;
    public static final int LISTS_MODS = 8;
    private static final String[] NAMED = {"isModLoaded", "isLoaded", "getModContainer", "forName", "loadClass",
        "getMethod", "getDeclaredMethod", "getField", "getDeclaredField", "containsKey", "contains", "getAllMods"};
    private static final int[] BITS = {ASKS, ASKS, ASKS, LOOKS, LOOKS, LOOKS, LOOKS, LOOKS, LOOKS, LIST_ASKS,
        LIST_ASKS, LISTS_MODS};

    private static final int LENGTHS = findLengths();

    static final String YES_OR_NO = "(Ljava/lang/String;)Z";
    private static final List<String> TEXTS_OWN = List.of("startsWith", "endsWith", "equalsIgnoreCase", "matches");
    private static final byte[][] OF_TEXT = TEXTS_OWN.stream().map(name -> name.getBytes(StandardCharsets.UTF_8))
            .toArray(byte[][]::new);
    private static final byte[] YES_OR_NO_BYTES = YES_OR_NO.getBytes(StandardCharsets.UTF_8);

    private ClassBytes() {
    }

    private static int findLengths() {
        int lengths = 0;
        for (String name : NAMED) {
            lengths |= 1 << name.length();
        }
        return lengths;
    }

    public static int findNamed(String name, String desc) {
        if (desc.equals(YES_OR_NO)) {
            return isOfText(name) ? 0 : ASKS;
        }
        for (int at = 0; at < NAMED.length; at++) {
            if (NAMED[at].equals(name)) {
                return BITS[at];
            }
        }
        return 0;
    }

    static boolean isOfText(String name) {
        return TEXTS_OWN.contains(name);
    }

    static int findNamed(byte[] bytes) {
        try {
            int size = PoolStarts.readShort(bytes, 8);
            int[] starts = PoolStarts.take(bytes);
            int bits = 0;
            for (int index = 1; index < size; index++) {
                int start = starts[index];
                byte tag = bytes[start];
                if (tag >= 9 && tag <= 11) {
                    int named = starts[PoolStarts.readShort(bytes, start + 3)];
                    int name = starts[PoolStarts.readShort(bytes, named + 1)];
                    bits |= isText(bytes, starts[PoolStarts.readShort(bytes, named + 3)], YES_OR_NO_BYTES)
                            ? findAsk(bytes, name) : findNamed(bytes, name);
                } else if (tag == 5 || tag == 6) {
                    index++;
                }
            }
            PoolStarts.giveBack(starts);
            return bits;
        } catch (ArrayIndexOutOfBoundsException | IllegalArgumentException e) {
            return -1;
        }
    }

    private static int findAsk(byte[] bytes, int start) {
        for (byte[] own : OF_TEXT) {
            if (isText(bytes, start, own)) {
                return 0;
            }
        }
        return ASKS;
    }

    private static boolean isText(byte[] bytes, int start, byte[] text) {
        int from = start + 3;
        return PoolStarts.readShort(bytes, start + 1) == text.length
                && Arrays.equals(bytes, from, from + text.length, text, 0, text.length);
    }

    private static int findNamed(byte[] bytes, int start) {
        int length = PoolStarts.readShort(bytes, start + 1);
        if (length >= Integer.SIZE || (LENGTHS & (1 << length)) == 0) {
            return 0;
        }
        for (int at = 0; at < NAMED.length; at++) {
            String name = NAMED[at];
            if (name.length() == length) {
                int in = 0;
                while (in < length && bytes[start + 3 + in] == name.charAt(in)) {
                    in++;
                }
                if (in == length) {
                    return BITS[at];
                }
            }
        }
        return 0;
    }

    public static boolean mentions(byte[] bytes, String text) {
        return mentions(bytes, text.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean mentions(byte[] bytes, byte[] wanted) {
        return find(bytes, wanted, 0) >= 0;
    }

    public static int find(byte[] bytes, byte[] wanted, int from) {
        return find(bytes, wanted, from, bytes.length);
    }

    static int find(byte[] bytes, byte[] wanted, int from, int to) {
        int last = wanted.length - 1;
        if (last < 0) {
            return from;
        }
        int[] step = STEPS.get();
        if (step == null) {
            step = new int[1 << Byte.SIZE];
            STEPS.set(step);
        }
        Arrays.fill(step, wanted.length);
        for (int in = 0; in < last; in++) {
            step[wanted[in] & 0xFF] = last - in;
        }
        for (int at = from; at + last < to; at += step[bytes[at + last] & 0xFF]) {
            int in = last;
            while (in >= 0 && bytes[at + in] == wanted[in]) {
                in--;
            }
            if (in < 0) {
                return at;
            }
        }
        return -1;
    }
}
