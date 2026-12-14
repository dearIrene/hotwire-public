package dev.moon.hotwire.ui.widgets;

public final class Overlay extends Part {
    private final Part under;
    private final Line over;

    public Overlay(Part under, Line over) {
        this.under = this.add(under);
        this.over = this.add(over.seeThrough());
        this.grow(1);
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.under.measure(canvas, room);
        this.over.measure(canvas, room);
        this.hugWidth = Math.max(this.under.findWidth(), this.over.findWidth());
        this.hugHeight = this.under.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        int tall = this.over.findHeight();
        this.under.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        this.over.lay(canvas, this.getX(), this.getY() + this.getHeight() - tall, this.getWidth(), tall);
    }
}
