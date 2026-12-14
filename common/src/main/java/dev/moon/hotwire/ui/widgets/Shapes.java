package dev.moon.hotwire.ui.widgets;

import java.util.ArrayList;
import java.util.List;

public final class Shapes {
    public static final int NO_MOUSE = -10000;

    private static final int SHADOW_CORNER_STEPS = 8;

    public enum Separator { THICK, THIN, LINES }

    @FunctionalInterface
    public interface ColorAt {
        int at(float x, float y);
    }

    private Shapes() {
    }

    public static int mouseIf(boolean getsMouse, int mouse) {
        return getsMouse ? mouse : NO_MOUSE;
    }

    public static float dragWithGive(float offset, double delta) {
        return offset + (float) delta * 0.025F * Math.min(1 / Math.abs(offset) / 2, 1);
    }

    public static List<int[]> nineSlices(int length, int spriteLength, int border, int step) {
        List<int[]> slices = new ArrayList<>();

        int edge = Math.min(border, length / 2);
        int middle = spriteLength - border * 2;
        if (edge > 0) {
            slices.add(new int[] {0, edge, 0});
        }
        for (int at = edge; middle > 0 && at < length - edge; ) {
            int from = (at - edge) % middle;
            int piece = Math.min(Math.min(step, middle - from), length - edge - at);
            slices.add(new int[] {at, piece, border + from});
            at += piece;
        }
        if (edge > 0) {
            slices.add(new int[] {length - edge, edge, spriteLength - edge});
        }
        return slices;
    }

    public static void fill(Canvas canvas, float x, float y, float x2, float y2, int argb) {
        fill(canvas, x, y, x2, y2, argb, argb, argb, argb);
    }

    public static void fill(Canvas canvas, float x, float y, float x2, float y2, int topLeft, int bottomLeft,
            int bottomRight, int topRight) {
        canvas.fillQuad(x, y, x, y2, x2, y2, x2, y, topLeft, bottomLeft, bottomRight, topRight);
    }

    public static void quad(Canvas canvas, float x1, float y1, float x2, float y2, float x3, float y3, float x4,
            float y4, int argb1, int argb2, int argb3, int argb4) {
        canvas.fillQuad(x1, y1, x2, y2, x3, y3, x4, y4, argb1, argb2, argb3, argb4);
    }

    public static void quadEitherWay(Canvas canvas, float x1, float y1, float x2, float y2, float x3, float y3,
            float x4, float y4, int argb1, int argb2, int argb3, int argb4) {
        float area = x1 * y2 - x2 * y1 + x2 * y3 - x3 * y2 + x3 * y4 - x4 * y3 + x4 * y1 - x1 * y4;
        if (area > 0) {
            quad(canvas, x1, y1, x4, y4, x3, y3, x2, y2, argb1, argb4, argb3, argb2);
        } else {
            quad(canvas, x1, y1, x2, y2, x3, y3, x4, y4, argb1, argb2, argb3, argb4);
        }
    }

    public static void triangle(Canvas canvas, float x1, float y1, int argb1, float x2, float y2, int argb2, float x3,
            float y3, int argb3) {
        quadEitherWay(canvas, x1, y1, x1, y1, x2, y2, x3, y3, argb1, argb1, argb2, argb3);
    }

    public static void horizontalLine(Canvas canvas, float x1, float x2, float y, int argb) {
        fill(canvas, Math.min(x1, x2), y, Math.max(x1, x2) + 1, y + 1, argb);
    }

    public static void verticalLine(Canvas canvas, float x, float y1, float y2, int argb) {
        fill(canvas, x, Math.min(y1, y2) + 1, x + 1, Math.max(y1, y2), argb);
    }

    public static void boxOutline(Canvas canvas, float x, float y, float x2, float y2, int argb) {
        horizontalLine(canvas, x, x2, y, argb);
        horizontalLine(canvas, x, x2, y2, argb);
        verticalLine(canvas, x, y, y2, argb);
        verticalLine(canvas, x2, y, y2, argb);
    }

    public static void boxOutline(Canvas canvas, float x, float y, float x2, float y2, int topLeft, int topRight,
            int bottomLeft, int bottomRight) {
        fill(canvas, x, y, x2 + 1, y + 1, topLeft, topLeft, topRight, topRight);
        fill(canvas, x, y2, x2 + 1, y2 + 1, bottomLeft, bottomLeft, bottomRight, bottomRight);
        fill(canvas, x, y + 1, x + 1, y2, topLeft, bottomLeft, bottomLeft, topLeft);
        fill(canvas, x2, y + 1, x2 + 1, y2, topRight, bottomRight, bottomRight, topRight);
    }

    public static void litOutline(Canvas canvas, float x, float y, float x2, float y2, ColorAt color, float lit,
            float alpha) {
        float right = x2 + 1;
        float bottom = y2 + 1;
        int topLeft = color.at(x, y);
        int topRight = color.at(right, y);
        int bottomLeft = color.at(x, bottom);
        int bottomRight = color.at(right, bottom);
        if (topLeft == topRight && topLeft == bottomLeft && topLeft == bottomRight) {
            boxOutline(canvas, x, y, x2, y2, lit(topLeft, lit, alpha));
        } else {
            boxOutline(canvas, x, y, x2, y2, lit(topLeft, lit, alpha), lit(topRight, lit, alpha),
                    lit(bottomLeft, lit, alpha), lit(bottomRight, lit, alpha));
        }
    }

    private static int lit(int argb, float lit, float alpha) {
        return Colors.fade(Colors.mix(0xFF000000, argb, lit), alpha);
    }

    public static void shadeOverList(Canvas canvas, float x, float y, float x2, float y2, float alpha) {
        softShadow(canvas, x, y, x2, y2, 5, Colors.fade(0x60000000, alpha));
    }

    public static void softShadow(Canvas canvas, float x, float y, float x2, float y2, float radius, int argb) {
        int clear = argb & 0xFFFFFF;
        fill(canvas, x, y, x2, y2, argb);
        fill(canvas, x, y - radius, x2, y, clear, argb, argb, clear);
        fill(canvas, x, y2, x2, y2 + radius, argb, clear, clear, argb);
        fill(canvas, x - radius, y, x, y2, clear, clear, argb, argb);
        fill(canvas, x2, y, x2 + radius, y2, argb, argb, clear, clear);
        fadingCorner(canvas, x, y, radius, Math.PI, argb);
        fadingCorner(canvas, x2, y, radius, Math.PI * 1.5, argb);
        fadingCorner(canvas, x2, y2, radius, 0, argb);
        fadingCorner(canvas, x, y2, radius, Math.PI / 2, argb);
    }

    private static void fadingCorner(Canvas canvas, float cx, float cy, float radius, double start, int argb) {
        int clear = argb & 0xFFFFFF;
        for (int i = 0; i < SHADOW_CORNER_STEPS; i++) {
            double from = start + Math.PI / 2 * i / SHADOW_CORNER_STEPS;
            double to = start + Math.PI / 2 * (i + 1) / SHADOW_CORNER_STEPS;
            float ax = cx + (float) Math.cos(from) * radius;
            float ay = cy + (float) Math.sin(from) * radius;
            float bx = cx + (float) Math.cos(to) * radius;
            float by = cy + (float) Math.sin(to) * radius;
            if ((ax - cx) * (by - cy) - (ay - cy) * (bx - cx) > 0) {
                float swapX = ax;
                float swapY = ay;
                ax = bx;
                ay = by;
                bx = swapX;
                by = swapY;
            }
            quad(canvas, bx, by, bx, by, cx, cy, ax, ay, clear, clear, argb, clear);
        }
    }

    private static void featherEdge(Canvas canvas, float xa, float ya, int argbA, float xb, float yb, int argbB,
            float dy) {
        if (xa > xb) {
            featherEdge(canvas, xb, yb, argbB, xa, ya, argbA, dy);
            return;
        }
        int clearA = argbA & 0xFFFFFF;
        int clearB = argbB & 0xFFFFFF;
        if (dy < 0) {
            quad(canvas, xa, ya + dy, xa, ya, xb, yb, xb, yb + dy, clearA, argbA, argbB, clearB);
        } else {
            quad(canvas, xa, ya, xa, ya + dy, xb, yb + dy, xb, yb, argbA, clearA, clearB, argbB);
        }
    }

    public static void separator(Canvas canvas, Separator style, float x1, float x2, float y, int argb1, int argb2,
            int shadow1, int shadow2, float thickness) {
        if (style != Separator.LINES) {
            float starting = style == Separator.THIN ? thickness / 2 : thickness;
            thinningLine(canvas, x1, x2, y + 1, shadow1, shadow2, starting);
            thinningLine(canvas, x1, x2, y, argb1, argb2, starting);
            return;
        }

        boolean titleOnRight = x1 < x2;
        float barX = titleOnRight ? x2 - 1 : x2;
        float lineLeft = titleOnRight ? x1 : barX + 1;
        float lineRight = titleOnRight ? barX : x1;
        if (lineRight > lineLeft) {
            fill(canvas, lineLeft, y + 0.5F, lineRight, y + 1.5F, shadow1, shadow1, shadow2, shadow2);
            fill(canvas, lineLeft, y - 0.5F, lineRight, y + 0.5F, argb1, argb1, argb2, argb2);
        }
        fill(canvas, barX, y + thickness / 2, barX + 1, y + thickness / 2 + 1, titleOnRight ? shadow2 : shadow1);
        fill(canvas, barX, y - thickness / 2, barX + 1, y + thickness / 2, titleOnRight ? argb2 : argb1);
    }

    private static void thinningLine(Canvas canvas, float x1, float x2, float y, int argb1, int argb2,
            float startingThickness) {
        float feather = 1F / Math.max(1, canvas.getGuiScale());
        int thin = x1 < x2 ? argb1 : argb2;
        int thick = x1 < x2 ? argb2 : argb1;
        float half = startingThickness / 2;
        featherEdge(canvas, x1, y - 0.25f, thin, x2, y - half, thick, -feather);
        featherEdge(canvas, x1, y + 0.25f, thin, x2, y + half, thick, feather);
        if (x1 < x2) {
            quad(canvas, x1, y - 0.25f, x1, y + 0.25f, x2, y + half, x2, y - half, argb1, argb1, argb2, argb2);
        } else {
            quad(canvas, x2, y - half, x2, y + half, x1, y + 0.25f, x1, y - 0.25f, argb1, argb1, argb2, argb2);
        }
    }

    public static final class Wobble {
        private static final float SPRING = 15;

        private float x;
        private float y;

        public void drag(double dx, double dy) {
            this.x = dragWithGive(this.x, dx);
            this.y = dragWithGive(this.y, dy);
        }

        public void springBack(float dt) {
            float k = EasedValue.computeFactor(SPRING, dt);
            this.x -= this.x * k;
            this.y -= this.y * k;

            if (Math.abs(this.x) < 0.01f && Math.abs(this.y) < 0.01f) {
                this.x = 0;
                this.y = 0;
            }
        }

        public float getX() {
            return this.x;
        }

        public float getY() {
            return this.y;
        }
    }
}
