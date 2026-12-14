package dev.moon.hotwire.ui.widgets;

import java.util.List;

final class Centered extends Part {
    private final Part inner;
    private final Part beside;
    private final List<Drawer> drawers;
    private float shiftX;
    private float shiftY;

    Centered(Part inner, Part beside, List<Drawer> drawers) {
        this.inner = this.add(inner);
        this.beside = beside;
        this.drawers = drawers;
        this.grow(1);
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.inner.measure(canvas, room);
        this.hugWidth = this.inner.findWidth();
        this.hugHeight = this.inner.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        int wide = Math.min(this.inner.findWidth(), this.getWidth());
        this.inner.lay(canvas, this.getX() + (this.getWidth() - wide) / 2, this.getY(), wide, this.getHeight());
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        int wide = Math.min(this.inner.findWidth(), this.getWidth());
        float off = 0;
        float tallOff = 0;
        for (Drawer drawer : this.drawers) {
            if (drawer.isVisible()) {
                off += drawer.getWidth() - drawer.findExactWidth();

                if (drawer.getHeight() > this.beside.getHeight()) {
                    tallOff = Math.max(tallOff, drawer.getHeight() - drawer.findExactHeight());
                }
            }
        }
        int room = this.getWidth() - wide;
        this.shiftX = room / 2f - Math.floorDiv(room, 2) + off / 2;
        this.shiftY = tallOff;

        canvas.pushClip(this.getX(), this.getY() - 1, this.getX() + this.getWidth(),
                this.getY() + this.getHeight() + 1);
        canvas.pushShift(this.shiftX, this.shiftY);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        canvas.popShift();
        canvas.popClip();
    }
}
