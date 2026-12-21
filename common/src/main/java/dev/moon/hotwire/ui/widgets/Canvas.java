package dev.moon.hotwire.ui.widgets;

import java.util.UUID;

public interface Canvas {
    void fill(int x0, int y0, int x1, int y1, int argb);

    void fillAcross(int x0, int y0, int x1, int y1, int leftArgb, int rightArgb);

    void drawText(String text, int x, int y, int argb);

    default void fill(float x0, float y0, float x1, float y1, int argb) {
        int left = (int) Math.floor(x0);
        int top = (int) Math.floor(y0);
        this.pushShift(x0 - left, y0 - top);
        this.fill(left, top, left + Math.round(x1 - x0), top + Math.round(y1 - y0), argb);
        this.popShift();
    }

    default void fillAcross(float x0, float y0, float x1, float y1, int leftArgb, int rightArgb) {
        int left = (int) Math.floor(x0);
        int top = (int) Math.floor(y0);
        this.pushShift(x0 - left, y0 - top);
        this.fillAcross(left, top, left + Math.round(x1 - x0), top + Math.round(y1 - y0), leftArgb, rightArgb);
        this.popShift();
    }

    default void drawText(String text, float x, float y, int argb) {
        int left = (int) Math.floor(x);
        int top = (int) Math.floor(y);
        this.pushShift(x - left, y - top);
        this.drawText(text, left, top, argb);
        this.popShift();
    }

    default void drawTextFlat(String text, int x, int y, int argb) {
        this.drawText(text, x, y, argb);
    }

    default void drawTextFlat(String text, float x, float y, int argb) {
        int left = (int) Math.floor(x);
        int top = (int) Math.floor(y);
        this.pushShift(x - left, y - top);
        this.drawTextFlat(text, left, top, argb);
        this.popShift();
    }

    default boolean drawImage(Image image, float x, float y, int width, int height, float alpha) {
        int left = (int) Math.floor(x);
        int top = (int) Math.floor(y);
        this.pushShift(x - left, y - top);
        boolean drawn = this.drawImage(image, left, top, width, height, alpha);
        this.popShift();
        return drawn;
    }

    int measureText(String text);

    default void drawLetters(String[] letters, float x, float y, int[] argb, boolean shadow) {
        int along = 0;
        for (int i = 0; i < letters.length; i++) {
            if (shadow) {
                this.drawText(letters[i], x + along, y, argb[i]);
            } else {
                this.drawTextFlat(letters[i], x + along, y, argb[i]);
            }
            along += this.measureText(letters[i]);
        }
    }

    String clip(String text, int width);

    boolean drawImage(Image image, int x, int y, int width, int height, float alpha);

    void pushClip(int x0, int y0, int x1, int y1);

    void popClip();

    void pushScale(float scale, float centerX, float centerY);

    void popScale();

    default void pushTurn(float radians, float centerX, float centerY) {
        this.pushScale(1, centerX, centerY);
    }

    default void pushScale(float scaleX, float scaleY, float centerX, float centerY) {
        this.pushScale((scaleX + scaleY) / 2, centerX, centerY);
    }

    default void fillQuad(float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, int argb1,
            int argb2, int argb3, int argb4) {
        this.fill((int) Math.floor(Math.min(Math.min(x1, x2), Math.min(x3, x4))),
                (int) Math.floor(Math.min(Math.min(y1, y2), Math.min(y3, y4))),
                (int) Math.ceil(Math.max(Math.max(x1, x2), Math.max(x3, x4))),
                (int) Math.ceil(Math.max(Math.max(y1, y2), Math.max(y3, y4))), argb1);
    }

    default int getBottom() {
        return Integer.MAX_VALUE / 2;
    }

    default int getRight() {
        return Integer.MAX_VALUE / 2;
    }

    default float getGuiScale() {
        return 1;
    }

    default boolean drawFace(UUID player, int x, int y, int side) {
        return false;
    }

    default void pushShift(float dx, float dy) {
    }

    default void popShift() {
    }

    default void drawIcon(String name, int x, int y, int side, int argb) {
    }

    default void drawButtonTexture(int x, int y, int width, int height, float alpha) {
        this.fill(x, y, x + width, y + height, Colors.fade(Palette.tintAt(0.5f, 0.5f), alpha));
    }

    default void drawStars(int x0, int y0, int x1, int y1, float alpha) {
    }

    interface Image {
        default void release() {
        }
    }

    enum Cursor { RESIZE_EW, RESIZE_NS, RESIZE_ALL }

    default void requestCursor(Cursor cursor) {
    }
}
