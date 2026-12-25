package dev.moon.hotwire.ui.widgets;

public final class Palette {
    public static final int BACKDROP = 0xE00A0810;
    public static final int PANEL = 0xF0120D1A;
    public static final int PANEL_EDGE = 0xFF251D38;
    public static final int HAIRLINE = 0xFF181223;
    public static final int ACCENT = 0xFFE06DAC;
    public static final int ACCENT_SOFT = 0xFF886CBC;
    public static final int ON = 0xFF9E7BE0;
    public static final int TEXT = 0xFFEBE6F6;
    public static final int DIM = 0xFF8F82B0;
    public static final int FAINT = 0xFF5F557A;

    public static final int PATH = 0xFFE8C170;
    public static final int BAD = 0xFFFF8A8A;

    public static final int GOLD = 0xFFFFC94D;

    public static final int WARN = 0xFFFFD166;

    public static final int GOOD = 0xFF8EE3A8;

    public static final int PINK = 0xFFE06299;

    public static final int OFF_TINT = 0xFFE04F61;
    public static final int TRACK = 0xFF1F1830;
    public static final int SCRIM = 0xC00A0810;

    public static volatile boolean textured;

    private static final int DARK_OUTLINE = 0xFF0B0812;

    private static final int TINT_GREY = 0xFFA0A0A0;

    private static volatile float tintStrength = 0.5f;

    private static final float TINT_BLACK = 0.3f;

    private static final float GLOW_TINT_MORE = 1.5f;
    private static final float GLOW_TINT_BLACK = 0.15f;

    private static final float TEXTURE_ALPHA = 0x80 / 255f;
    private static final float BACKING = 0.92f;

    private static final float FLOW = 1;
    private static final float SPREAD = 0.55f / 18;

    static final float DOWN = 0.25f;
    private static float screenWide = 640;
    private static float screenTall = 360;

    private static final float LEAN = 0.04f;
    private static final float LEAN_SPEED = 4;

    private static float followX = Float.NaN;
    private static float followY = Float.NaN;
    private static float pointerU = 0.5f;
    private static float pointerV = 0.5f;
    private static long leanAt;

    private static volatile boolean stars = true;

    private static volatile boolean sliders;

    private Palette() {
    }

    public static void use(boolean modernMenu) {
        textured = modernMenu;
    }

    public static void useTint(float strength) {
        tintStrength = strength;
    }

    public static int outline() {
        return textured ? DARK_OUTLINE : PANEL_EDGE;
    }

    public static int tintAt(float u, float v) {
        boolean glow = Element.isGlowing();
        int tint = Colors.mix(TINT_GREY, Colors.mix(ON, ACCENT, waveAt(u * screenWide, v * screenTall)),
                glow ? Math.min(1, tintStrength * GLOW_TINT_MORE) : tintStrength);
        return Colors.mix(tint, 0xFF000000, glow ? GLOW_TINT_BLACK : TINT_BLACK);
    }

    public static float waveAt(float x, float y) {
        long now = FrameTime.now();
        lean(now);
        float leanX = x + getLeanX();
        float leanY = y + getLeanY();
        double phase = now / 1e9 * FLOW - (leanX + leanY * DOWN) * SPREAD;
        return (float) (0.5 + 0.5 * Math.sin(phase));
    }

    public static float getLeanX() {
        lean(FrameTime.now());
        return (0.5f - followX / screenWide) * 2 * LEAN * screenWide;
    }

    public static float getLeanY() {
        lean(FrameTime.now());
        return (0.5f - followY / screenTall) * 2 * LEAN * screenTall;
    }

    public static float getScreenWide() {
        return screenWide;
    }

    public static float getScreenTall() {
        return screenTall;
    }

    public static float getFollowX() {
        lean(FrameTime.now());
        return followX;
    }

    public static float getFollowY() {
        lean(FrameTime.now());
        return followY;
    }

    public static void useStars(boolean shown) {
        stars = shown;
    }

    public static void useSliders(boolean slide) {
        sliders = slide;
    }

    public static boolean isSliders() {
        return sliders;
    }

    public static void stars(Canvas canvas, int x0, int y0, int x1, int y1, float alpha) {
        if (stars && !Element.isGlowing()) {
            canvas.drawStars(x0, y0, x1, y1, alpha);
        }
    }

    public static void noteScreen(int wide, int tall) {
        screenWide = Math.max(1, wide);
        screenTall = Math.max(1, tall);
    }

    public static void notePointer(float u, float v) {
        pointerU = Math.clamp(u, 0, 1);
        pointerV = Math.clamp(v, 0, 1);
    }

    private static void lean(long now) {
        if (now - leanAt < 1_000_000) {
            return;
        }
        float dt = leanAt == 0 ? 0 : Math.min(0.1f, (now - leanAt) / 1e9f);
        leanAt = now;
        float x = pointerU * screenWide;
        float y = pointerV * screenTall;
        if (Float.isNaN(followX)) {
            followX = x;
            followY = y;
        }
        float k = EasedValue.computeFactor(LEAN_SPEED, dt);
        followX += (x - followX) * k;
        followY += (y - followY) * k;
    }

    public static void box(Canvas canvas, int x0, int y0, int x1, int y1, int flat, int edge, float alpha) {
        if (!textured) {
            canvas.fill(x0, y0, x1, y1, Colors.fade(edge, alpha));
            canvas.fill(x0 + 1, y0 + 1, x1 - 1, y1 - 1, Colors.fade(flat, alpha));
            stars(canvas, x0 + 1, y0 + 1, x1 - 1, y1 - 1, alpha);
            return;
        }
        face(canvas, x0, y0, x1, y1, flat, alpha);
        Shapes.boxOutline(canvas, x0, y0, x1 - 1, y1 - 1, Colors.fade(edge, alpha));
    }

    public static void backing(Canvas canvas, int x0, int y0, int x1, int y1, float alpha) {
        canvas.fill(x0, y0, x1, y1, Colors.fade(BACKDROP | 0xFF000000, alpha * BACKING));
    }

    public static void panel(Canvas canvas, int x0, int y0, int x1, int y1, int flat, float alpha) {
        if (textured) {
            box(canvas, x0, y0, x1, y1, flat, outline(), alpha);
        } else {
            canvas.fill(x0, y0, x1, y1, Colors.fade(flat, alpha));
            stars(canvas, x0, y0, x1, y1, alpha);
        }
    }

    public static void outlinedFace(Canvas canvas, int x0, int y0, int x1, int y1, int flat, float alpha) {
        int in = textured ? 0 : 1;
        face(canvas, x0 + in, y0 + in, x1 - in, y1 - in, flat, alpha);
    }

    public static void card(Canvas canvas, int x0, int y0, int x1, int y1, float lit, float in, float alpha) {
        face(canvas, x0, y0, x1, y1, PANEL, alpha);

        int left = Colors.fade(Colors.mix(outline(), ON, lit), alpha);
        int right = Colors.fade(Colors.mix(outline(), ACCENT, lit), alpha);
        Shapes.boxOutline(canvas, x0 + in, y0 + in, x1 - 1 - in, y1 - 1 - in, left, right, left, right);
    }

    public static void picked(Canvas canvas, int x0, int y0, int x1, int y1, float amount) {
        canvas.fill(x0, y0, x1, y1, Colors.fade(ON, amount * (textured ? 0.05f : 0.12f)));
        if (!textured) {
            float middle = (y0 + y1) / 2f;
            float half = (y1 - y0) / 2f * Math.clamp(amount, 0, 1);
            canvas.fill(x0, middle - half, x0 + 2, middle + half, Colors.fade(ON, amount));
        }
    }

    public static void face(Canvas canvas, int x0, int y0, int x1, int y1, int flat, float alpha) {
        if (textured) {
            canvas.drawButtonTexture(x0, y0, x1 - x0, y1 - y0, alpha * TEXTURE_ALPHA);
        } else {
            canvas.fill(x0, y0, x1, y1, Colors.fade(flat, alpha));
        }
        stars(canvas, x0, y0, x1, y1, alpha);
    }
}
