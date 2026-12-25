package dev.moon.hotwire.ui.widgets;

public final class Starfield {
    public interface Sink {
        void star(float x0, float y0, float x1, float y1, int argb);
    }

    private static final int TILE = 96;

    private static final int[] COUNT = {5, 2, 1};
    private static final float[] SIDE = {2, 3, 5};
    private static final float[] DEPTH = {0.6f, 1.4f, 2.6f};
    private static final float[] BRIGHT = {0.3f, 0.42f, 0.55f};

    private static final float TWINKLE = 1.4f;

    private static final float REACH = 1.5f;

    private static final float DRIFT = 0.12f;
    private static final double[] DRIFTED = new double[COUNT.length];

    private static final float FLOAT = 1.5f;
    private static final double FLOAT_X = 1 / Math.hypot(1, Palette.DOWN);
    private static final double FLOAT_Y = Palette.DOWN / Math.hypot(1, Palette.DOWN);

    private Starfield() {
    }

    public static void drift(float down) {
        for (int layer = 0; layer < DRIFTED.length; layer++) {
            DRIFTED[layer] += down * DEPTH[layer] * DRIFT;
        }
    }

    public static void paint(float left, float top, float right, float bottom, float guiScale, float alpha, Sink sink) {
        if (alpha <= 0.01f || right <= left || bottom <= top) {
            return;
        }
        double seconds = FrameTime.now() / 1e9;
        float mouseX = Palette.getFollowX();
        float mouseY = Palette.getFollowY();
        float reach = REACH * (float) Math.hypot(Palette.getScreenWide(), Palette.getScreenTall());
        for (int layer = 0; layer < COUNT.length; layer++) {
            double floated = seconds * FLOAT * DEPTH[layer];
            double drifted = DRIFTED[layer] + floated * FLOAT_Y;
            float driftedY = (float) (drifted - Math.floor(drifted / TILE) * TILE);
            int tilesDown = (int) Math.floor(drifted / TILE);
            double across = floated * FLOAT_X;
            float driftedX = (float) (across - Math.floor(across / TILE) * TILE);
            int tilesRight = (int) Math.floor(across / TILE);

            float leanX = Palette.getLeanX() * DEPTH[layer];
            float leanY = Palette.getLeanY() * DEPTH[layer];
            float side = SIDE[layer] / Math.max(1, guiScale);

            float reachX = Math.abs(leanX);
            float reachY = Math.abs(leanY);
            int fromX = Math.floorDiv((int) Math.floor(left - driftedX - reachX - side), TILE);
            int toX = Math.floorDiv((int) Math.floor(right - driftedX + reachX), TILE);
            int fromY = Math.floorDiv((int) Math.floor(top - driftedY - reachY - side), TILE);
            int toY = Math.floorDiv((int) Math.floor(bottom - driftedY + reachY), TILE);
            for (int tileX = fromX; tileX <= toX; tileX++) {
                for (int tileY = fromY; tileY <= toY; tileY++) {
                    for (int i = 0; i < COUNT[layer]; i++) {
                        int fieldY = tileY - tilesDown;
                        int fieldX = tileX - tilesRight;
                        int hash = mix(fieldX * 0x8DA6B343 ^ fieldY * 0xD8163841 ^ layer * 0xCB1AB31F ^ i * 0x165667B1);
                        int more = mix(hash);
                        float baseX = tileX * TILE + driftedX + (hash >>> 16) / 65536f * TILE;
                        float baseY = tileY * TILE + driftedY + (more >>> 16) / 65536f * TILE;

                        if (baseX + reachX + side <= left || baseX - reachX >= right
                                || baseY + reachY + side <= top || baseY - reachY >= bottom) {
                            continue;
                        }
                        double farX = baseX - mouseX;
                        double farY = baseY - mouseY;
                        float near = Math.max(0, 1 - (float) Math.sqrt(farX * farX + farY * farY) / reach);
                        float x = baseX - leanX * near;
                        float y = baseY - leanY * near;
                        float x0 = Math.max(x, left);
                        float y0 = Math.max(y, top);
                        float x1 = Math.min(x + side, right);
                        float y1 = Math.min(y + side, bottom);
                        if (x1 <= x0 || y1 <= y0) {
                            continue;
                        }
                        float speed = TWINKLE * (0.6f + (more & 0xFF) / 255f * 0.8f);
                        float twinkle = 0.7f + 0.3f * (float) Math.sin(seconds * speed + (hash & 0xFFFF));
                        sink.star(x0, y0, x1, y1, Colors.fade(Palette.TEXT, alpha * BRIGHT[layer] * twinkle));
                    }
                }
            }
        }
    }

    static int mix(int hash) {
        int h = hash;
        h ^= h >>> 16;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        h *= 0xC2B2AE35;
        h ^= h >>> 16;
        return h;
    }
}
