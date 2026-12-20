package dev.moon.hotwire.ui.widgets;

import java.util.function.BooleanSupplier;

public final class Flip extends Part {
    private static final int WIDTH = 12;
    private static final int HEIGHT = 12;
    private static final float PULSE_SPEED = 6;

    private static final int POWER = 9;

    private static final int TRACK_WIDTH = 20;
    private static final int TRACK_HEIGHT = 10;

    private final BooleanSupplier on;
    private final Runnable action;

    private final EasedValue fill = EasedValue.ofSpeed(18);

    private final EasedValue lit = EasedValue.ofSpeed(14);

    private final EasedValue pop = EasedValue.ofSpeed(9);
    private boolean power;
    private boolean slider;
    private BooleanSupplier usable = () -> true;
    private BooleanSupplier pending = () -> false;
    private BooleanSupplier struck = () -> false;
    private boolean active = true;
    private boolean waiting;
    private float clock;

    public Flip(BooleanSupplier on, Runnable action) {
        this.on = on;
        this.action = action;
        this.width(WIDTH).height(HEIGHT);
    }

    public Flip power() {
        this.power = true;

        this.slider = Palette.isSliders();
        if (this.slider) {
            this.width(TRACK_WIDTH);
        }
        return this;
    }

    public Flip active(BooleanSupplier usable) {
        this.usable = usable;
        return this;
    }

    public Flip struck(BooleanSupplier stuck) {
        this.struck = stuck;
        return this;
    }

    public Flip pending(BooleanSupplier asked) {
        this.pending = asked;
        return this;
    }

    @Override
    public void step(float dt) {
        this.active = this.usable.getAsBoolean();
        this.waiting = this.pending.getAsBoolean();
        this.clock = this.waiting ? this.clock + dt : 0;
        boolean hovered = this.active && this.isHovered();
        this.fill.to(this.on.getAsBoolean() ? (hovered ? 0.8f : 1) : (hovered ? 0.2f : 0));
        this.fill.step(dt);
        this.lit.to(this.on.getAsBoolean() ? 1 : 0);
        this.lit.step(dt);
        this.pop.to(0);
        this.pop.step(dt);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        float t = this.fill.getValue();
        int ink = this.active ? Colors.mix(Palette.OFF_TINT, Palette.ON, this.power ? this.lit.getValue()
                : this.on.getAsBoolean() ? 1 : 0) : Palette.PANEL_EDGE;

        if (this.active) {
            ink = Colors.mix(ink, Palette.TEXT, this.getHoverGlow() * 0.15f);
        }
        float pulse = this.waiting ? 0.55f + 0.45f * (float) Math.cos(this.clock * PULSE_SPEED) : 1;
        int face = Colors.fade(ink, alpha * pulse);
        int shadow = Colors.fade(Colors.mix(0xFF000000, ink, 0.25f), alpha * pulse);
        float half = (HEIGHT - 1) / 2f;
        if (this.slider) {
            int still = Colors.fade(Colors.mix(Palette.PANEL_EDGE, Palette.ON, 0.45f), alpha * pulse);
            this.paintSlider(canvas, this.active ? face : still, shadow, alpha * pulse);
            return;
        }
        if (this.power) {
            this.paintPower(canvas, face);
            return;
        }
        float cx = this.getX() + half;
        float cy = this.getY() + half;
        Shapes.boxOutline(canvas, cx - half + 1, cy - half + 1, cx + half, cy + half, shadow);
        Shapes.boxOutline(canvas, cx - half, cy - half, cx + half - 1, cy + half - 1, face);
        if (t > 0.05f) {
            float inner = half * 0.65f * t * 0.9f;
            Shapes.fill(canvas, cx - inner + 1, cy - inner + 1, cx + inner + 1, cy + inner + 1, shadow);
            Shapes.fill(canvas, cx - inner, cy - inner, cx + inner, cy + inner, face);
        }
    }

    private void paintPower(Canvas canvas, int face) {
        int x = this.getX() + (WIDTH - POWER) / 2;
        int y = this.getY() + (HEIGHT - POWER) / 2;

        float glow = this.active ? this.getHoverGlow() : 0;
        float grow = 1.6f + 0.25f * glow + 0.35f * this.pop.getValue();
        canvas.pushScale(grow, x + POWER / 2f, y + POWER / 2f);

        canvas.drawIcon("power", x, y, POWER, face);
        if (this.struck.getAsBoolean()) {
            for (int at = -1; at <= POWER; at++) {
                canvas.fill(x + at, y + at, x + at + 1, y + at + 1, face);
            }
        }
        canvas.popScale();
    }

    private void paintSlider(Canvas canvas, int face, int shadow, float alpha) {
        float x = this.getX();
        float y = this.getY() + (HEIGHT - TRACK_HEIGHT) / 2f;
        float lit = this.lit.getValue();
        float glow = this.active ? this.getHoverGlow() : 0;
        Shapes.fill(canvas, x + 1, y + 1, x + TRACK_WIDTH - 1, y + TRACK_HEIGHT - 1,
                Colors.fade(Colors.mix(Palette.TRACK, face, 0.18f + 0.3f * lit), alpha));
        Shapes.boxOutline(canvas, x + 1, y + 1, x + TRACK_WIDTH, y + TRACK_HEIGHT, shadow);
        Shapes.boxOutline(canvas, x, y, x + TRACK_WIDTH - 1, y + TRACK_HEIGHT - 1, face);
        float knob = TRACK_HEIGHT - 4;
        float knobX = x + 2 + (TRACK_WIDTH - 5 - knob) * lit + 0.5f * this.pop.getValue();
        float grow = 0.5f * glow;
        Shapes.fill(canvas, knobX + 1 - grow, y + 3 - grow, knobX + knob + 1 + grow, y + 2 + knob + 1 + grow, shadow);
        Shapes.fill(canvas, knobX - grow, y + 2 - grow, knobX + knob + grow, y + 2 + knob + grow, face);
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        if (this.active && button == 0) {
            Clicks.play();
            this.pop.snap(1);
            this.action.run();
        }
        return true;
    }
}
