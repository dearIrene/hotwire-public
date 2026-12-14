package dev.moon.hotwire.ui.widgets;

import java.util.function.BooleanSupplier;
import java.util.function.ObjIntConsumer;
import org.jspecify.annotations.Nullable;

public final class Reveal extends Part {
    private static final float DETAILS_MOST = 2;
    private final Part column;
    private final Part name;
    private final Part details;
    private final int gap;
    private final BooleanSupplier wanted;
    private final EasedValue shown = EasedValue.ofSpeed(14);

    private @Nullable Part beside;

    private @Nullable ObjIntConsumer<Canvas> fitting;

    public Reveal(Part name, Part details, int gap, BooleanSupplier wanted) {
        this.name = name;
        this.details = details;
        this.gap = gap;
        this.wanted = wanted;
        this.column = this.add(Kit.column(name, details).gap(gap));
    }

    public Reveal fading(Part more) {
        this.beside = more;
        return this;
    }

    public Reveal beforeMeasure(ObjIntConsumer<Canvas> fit) {
        this.fitting = fit;
        return this;
    }

    @Override
    public void measure(Canvas canvas, int room) {
        if (this.fitting != null) {
            this.fitting.accept(canvas, room);
        }
        this.column.measure(canvas, room);
        this.hugWidth = this.column.findWidth();
        this.hugHeight = this.column.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.column.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
    }

    @Override
    public void step(float dt) {
        this.shown.to(this.wanted.getAsBoolean() ? 1 : 0);
        this.shown.step(dt);
        float t = this.shown.getValue();
        this.details.setAlpha(t);
        if (this.beside != null) {
            this.beside.setAlpha(t);
        }

        float middle = (this.details.getHeight() + this.gap) / 2f;
        this.name.setLift(middle * (1 - t));
        this.details.setLift(Math.min(middle, DETAILS_MOST) * (1 - t));
        super.step(dt);
    }

    @Override
    protected boolean takesPointer() {
        return false;
    }
}
