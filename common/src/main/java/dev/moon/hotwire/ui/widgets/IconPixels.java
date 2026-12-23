package dev.moon.hotwire.ui.widgets;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

public final class IconPixels {
    public static final int LIST_BOX = 32;
    public static final int SMALL_LIST_BOX = 16;
    public static final int STORE_BOX = 24;

    static final int MAX_SIZE = 256;

    private static final int PICTURE_SIZE = 1024;

    private final int width;
    private final int height;
    private final int[] argb;

    private IconPixels(int width, int height, int[] argb) {
        this.width = width;
        this.height = height;
        this.argb = argb;
    }

    public static @Nullable IconPixels of(int width, int height, int[] argb) {
        if (width <= 0 || height <= 0 || argb.length < width * height) {
            return null;
        }
        int block = block(width, height, argb);
        IconPixels retained = block == 1 ? new IconPixels(width, height, argb)
                : reduce(width, height, argb, block);
        int side = Math.max(retained.width, retained.height);
        return side <= MAX_SIZE ? retained
                : retained.scale(fit(retained.width, side, MAX_SIZE), fit(retained.height, side, MAX_SIZE));
    }

    public static @Nullable IconPixels ofPicture(int width, int height, int[] argb) {
        if (width <= 0 || height <= 0 || argb.length < width * height) {
            return null;
        }
        IconPixels whole = new IconPixels(width, height, argb);
        int side = Math.max(width, height);
        return side <= PICTURE_SIZE ? whole
                : whole.scale(fit(width, side, PICTURE_SIZE), fit(height, side, PICTURE_SIZE));
    }

    public int getWidth() {
        return this.width;
    }

    public int getHeight() {
        return this.height;
    }

    public int[] makeFitted(int width, int height) {
        return width == this.width && height == this.height ? this.argb.clone() : this.scale(width, height).argb;
    }

    public int[] makeSquare(int size) {
        int side = Math.max(this.width, this.height);
        int width = fit(this.width, side, size);
        int height = fit(this.height, side, size);
        IconPixels fitted = this.scale(width, height);
        int[] out = new int[size * size];
        int left = (size - width) / 2;
        int top = (size - height) / 2;
        for (int y = 0; y < height; y++) {
            System.arraycopy(fitted.argb, y * width, out, (top + y) * size + left, width);
        }
        return out;
    }

    private static int fit(int length, int side, int size) {
        return Math.max(1, Math.round((float) length * size / side));
    }

    private static int block(int width, int height, int[] argb) {
        for (int size = computeGcd(width, height); size > 1; size--) {
            if (width % size == 0 && height % size == 0 && isEven(width, height, argb, size)) {
                return size;
            }
        }
        return 1;
    }

    private static boolean isEven(int width, int height, int[] argb, int size) {
        for (int y = 0; y < height; y++) {
            int corner = (y - y % size) * width;
            for (int x = 0; x < width; x++) {
                if (toVisible(argb[y * width + x]) != toVisible(argb[corner + x - x % size])) {
                    return false;
                }
            }
        }
        return true;
    }

    private static int toVisible(int argb) {
        return argb >>> 24 == 0 ? 0 : argb;
    }

    private static IconPixels reduce(int width, int height, int[] argb, int block) {
        int[] out = new int[(width / block) * (height / block)];
        for (int y = 0; y < height / block; y++) {
            for (int x = 0; x < width / block; x++) {
                out[y * (width / block) + x] = argb[y * block * width + x * block];
            }
        }
        return new IconPixels(width / block, height / block, out);
    }

    private static int computeGcd(int a, int b) {
        return b == 0 ? a : computeGcd(b, a % b);
    }

    private IconPixels scale(int toWidth, int toHeight) {
        if (toWidth == this.width && toHeight == this.height) {
            return this;
        }
        int[] out = new int[toWidth * toHeight];

        float[] row = new float[this.width * 4];
        float[] across = new float[toWidth * 4];
        float[] both = new float[toWidth * 4];

        int held = -1;
        double step = (double) this.height / toHeight;
        for (int y = 0; y < toHeight; y++) {
            Arrays.fill(both, 0);
            double start = y * step;
            double end = start + step;
            for (int j = (int) start; j < end && j < this.height; j++) {
                float weight = findWeight(start, end, step, j);
                if (weight <= 0) {
                    continue;
                }
                if (held != j) {
                    held = j;
                    this.scaleRow(j, row, across, toWidth);
                }
                for (int i = 0; i < both.length; i++) {
                    both[i] += across[i] * weight;
                }
            }
            for (int x = 0; x < toWidth; x++) {
                float alpha = both[x * 4];
                if (alpha * 255 >= 0.5f) {
                    out[y * toWidth + x] = (toChannel(alpha * 255) << 24) | (toChannel(both[x * 4 + 1] / alpha) << 16)
                            | (toChannel(both[x * 4 + 2] / alpha) << 8) | toChannel(both[x * 4 + 3] / alpha);
                }
            }
        }
        return new IconPixels(toWidth, toHeight, out);
    }

    private void scaleRow(int y, float[] row, float[] across, int to) {
        for (int x = 0; x < this.width; x++) {
            int pixel = this.argb[y * this.width + x];
            float alpha = (pixel >>> 24) / 255f;
            row[x * 4] = alpha;
            row[x * 4 + 1] = ((pixel >>> 16) & 0xFF) * alpha;
            row[x * 4 + 2] = ((pixel >>> 8) & 0xFF) * alpha;
            row[x * 4 + 3] = (pixel & 0xFF) * alpha;
        }
        Arrays.fill(across, 0);
        double step = (double) this.width / to;
        for (int i = 0; i < to; i++) {
            double start = i * step;
            double end = start + step;
            for (int j = (int) start; j < end && j < this.width; j++) {
                float weight = findWeight(start, end, step, j);
                if (weight > 0) {
                    for (int c = 0; c < 4; c++) {
                        across[i * 4 + c] += row[j * 4 + c] * weight;
                    }
                }
            }
        }
    }

    private static float findWeight(double start, double end, double step, int j) {
        return (float) ((Math.min(end, j + 1) - Math.max(start, j)) / step);
    }

    private static int toChannel(float value) {
        return Math.max(0, Math.min(255, Math.round(value)));
    }
}
