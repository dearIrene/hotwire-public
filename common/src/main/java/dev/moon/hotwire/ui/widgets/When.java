package dev.moon.hotwire.ui.widgets;

import java.util.function.BooleanSupplier;

final class When extends Part {
    private final BooleanSupplier shown;
    private final Part inner;
    private boolean now;

    When(BooleanSupplier shown, Part inner) {
        this.shown = shown;
        this.inner = this.add(inner);
        this.now = shown.getAsBoolean();
        inner.setVisible(this.now);
    }

    @Override
    public void step(float dt) {
        boolean wanted = this.shown.getAsBoolean();
        if (wanted != this.now) {
            this.now = wanted;
            this.inner.setVisible(wanted);
            markChanged();
        }
        super.step(dt);
    }

    @Override
    public void measure(Canvas canvas, int room) {
        if (!this.now) {
            this.hugWidth = 0;
            this.hugHeight = 0;
            return;
        }
        this.inner.measure(canvas, room);
        this.hugWidth = this.inner.findWidth();
        this.hugHeight = this.inner.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.inner.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
    }
}
