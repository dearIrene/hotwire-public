package dev.moon.hotwire.ui.widgets;

import java.util.function.BooleanSupplier;

final class Gate extends Part {
    private final Part inner;
    private final BooleanSupplier usable;

    Gate(Part inner, BooleanSupplier usable) {
        this.inner = this.add(inner);
        this.usable = usable;
    }

    @Override
    public boolean open() {
        return this.isVisible() && this.usable.getAsBoolean();
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.inner.measure(canvas, room);
        this.hugWidth = this.inner.findWidth();
        this.hugHeight = this.inner.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.inner.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
    }
}
