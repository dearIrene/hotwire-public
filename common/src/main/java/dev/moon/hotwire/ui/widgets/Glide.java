package dev.moon.hotwire.ui.widgets;

import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;

public final class Glide {
    static final float EDGE_GIVE = 16;
    private static final float WHEEL_DIRECT = 0.6f;
    private static final float WHEEL_GLIDE = 2.5f;
    private static final float FRICTION = 5;

    private static final float EDGE_FRICTION = 45;
    private static final float STOP = 8;

    private static final float CARRY = 0.6f;
    private static final float MIN_START = 200;
    private static final float SPRING = 15;
    private static final long WINDOW_NANOS = 80_000_000L;

    private static final long HOLD_NANOS = 100_000_000L;
    private static final long DRAG_HOLD_NANOS = 2_000_000_000L;

    private static boolean dragging;
    private static @Nullable Glide dragged;

    private record Sample(long at, float moved) {
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private float at;
    private float momentum;
    private long touched;

    private float limitedTo = Float.NaN;

    public static void duringDrag(Runnable scroll) {
        dragging = true;
        try {
            scroll.run();
        } finally {
            dragging = false;
        }
    }

    public static void letGo() {
        Glide glide = dragged;
        dragged = null;
        if (glide != null) {
            glide.fling();
        }
    }

    public float get() {
        return this.at;
    }

    public void set(float at) {
        this.at = at;
        this.momentum = 0;
        this.limitedTo = Float.NaN;
    }

    public void limit(float most) {
        if (Float.isNaN(this.limitedTo) || most < this.limitedTo) {
            float over = Float.isNaN(this.limitedTo) ? 0 : Math.max(0, this.at - this.limitedTo);
            this.at = Math.min(this.at, most + over);
        }
        this.limitedTo = most;
    }

    public void scroll(float moved, float most) {
        this.touched = System.nanoTime();
        if (dragging) {
            this.drag(moved, most);
            return;
        }

        if (Math.signum(this.momentum) != Math.signum(moved)) {
            this.momentum = 0;
        }
        this.at += this.give(moved * WHEEL_DIRECT, most);
        this.momentum += moved * WHEEL_GLIDE;
    }

    private void drag(float moved, float most) {
        if (dragged != this) {
            this.momentum = 0;
            this.samples.clear();
            dragged = this;
        }
        long now = this.touched;
        this.samples.addLast(new Sample(now, moved));
        while (now - this.samples.getFirst().at() > WINDOW_NANOS) {
            this.samples.removeFirst();
        }
        float over = this.at - Math.clamp(this.at, 0, most);

        this.at += over * moved > 0 ? moved * Math.min(1 / Math.abs(over), 1) : moved;
    }

    private void fling() {
        long now = System.nanoTime();
        float moved = 0;
        for (Sample sample : this.samples) {
            if (now - sample.at() <= WINDOW_NANOS) {
                moved += sample.moved();
            }
        }
        this.samples.clear();
        float speed = moved / (WINDOW_NANOS / 1e9f);
        this.momentum = Math.abs(speed) > MIN_START ? speed * CARRY : 0;
        this.touched = now;
    }

    private float give(float moved, float most) {
        boolean outward = moved < 0 ? this.at + moved < 0 : this.at + moved > most;
        if (!outward) {
            return moved;
        }
        float over = Math.max(-this.at, this.at - most);
        return moved / (1 + Math.max(0, over) / EDGE_GIVE);
    }

    public void step(float dt, float most) {
        if (this.momentum != 0) {
            this.at += this.give(this.momentum * dt, most);
            boolean past = this.at < 0 || this.at > most;
            this.momentum *= (float) Math.exp(-dt * (past ? EDGE_FRICTION : FRICTION));
            if (Math.abs(this.momentum) < STOP) {
                this.momentum = 0;
            } else {
                this.touched = System.nanoTime();
            }
        }
        long since = System.nanoTime() - this.touched;

        boolean held = since < HOLD_NANOS || (dragged == this && since < DRAG_HOLD_NANOS);
        if (!held) {
            float inside = Math.clamp(this.at, 0, most);
            this.at += (inside - this.at) * EasedValue.computeFactor(SPRING, dt);
            if (Math.abs(inside - this.at) < 0.01f) {
                this.at = inside;
            }
        }
    }
}
