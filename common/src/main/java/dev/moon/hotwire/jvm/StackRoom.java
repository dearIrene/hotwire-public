package dev.moon.hotwire.jvm;

public final class StackRoom {
    private static final int FRAMES = 1000;
    @SuppressWarnings("unused")
    private static volatile long kept;

    private StackRoom() {
    }

    public static void make() {
        kept = go(FRAMES, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
    }

    private static long go(int left, long a, long b, long c, long d, long e, long f, long g, long h, long i, long j,
            long k, long l, long m, long n, long o, long p) {
        if (left == 0) {
            return a ^ p;
        }
        long below = go(left - 1, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, a + left);
        return below + a + b + c + d + e + f + g + h + i + j + k + l + m + n + o + p;
    }
}
