package dev.moon.hotwire.classfile;

import java.nio.charset.StandardCharsets;

public final class PoolStarts {
    private static final ThreadLocal<int[]> SPARE = new ThreadLocal<>();

    private PoolStarts() {
    }

    public static int[] take(byte[] bytes) {
        int size = readShort(bytes, 8);
        int[] starts = SPARE.get();
        SPARE.remove();
        if (starts == null || starts.length < size) {
            starts = new int[Math.max(size, 1024)];
        }
        int at = 10;
        for (int index = 1; index < size; index++) {
            starts[index] = at;
            switch (bytes[at]) {
                case 1 -> at += 3 + readShort(bytes, at + 1);
                case 3, 4, 9, 10, 11, 12, 17, 18 -> at += 5;
                case 5, 6 -> {
                    at += 9;
                    index++;
                }
                case 7, 8, 16, 19, 20 -> at += 3;
                case 15 -> at += 4;
                default -> throw new IllegalArgumentException("no constant of a class: " + bytes[at]);
            }
        }
        starts[0] = at;
        return starts;
    }

    public static void giveBack(int[] starts) {
        SPARE.set(starts);
    }

    public static int readShort(byte[] bytes, int at) {
        return ((bytes[at] & 0xFF) << 8) | (bytes[at + 1] & 0xFF);
    }

    public static String readText(byte[] bytes, int start) {
        int length = readShort(bytes, start + 1);
        int from = start + 3;
        for (int at = from; at < from + length; at++) {
            if (bytes[at] < 0) {
                return readWide(bytes, from, length);
            }
        }
        return new String(bytes, from, length, StandardCharsets.ISO_8859_1);
    }

    private static String readWide(byte[] bytes, int from, int length) {
        StringBuilder text = new StringBuilder(length);
        for (int at = from; at < from + length; at++) {
            int first = bytes[at];
            if (first >= 0) {
                text.append((char) first);
            } else if ((first & 0xE0) == 0xC0) {
                text.append((char) (((first & 0x1F) << 6) | (bytes[++at] & 0x3F)));
            } else {
                text.append((char) (((first & 0xF) << 12) | ((bytes[++at] & 0x3F) << 6) | (bytes[++at] & 0x3F)));
            }
        }
        return text.toString();
    }

    public static boolean isText(byte[] bytes, int start, String text) {
        if (readShort(bytes, start + 1) != text.length()) {
            return false;
        }
        int in = 0;
        while (in < text.length() && bytes[start + 3 + in] == text.charAt(in)) {
            in++;
        }
        return in == text.length();
    }
}
