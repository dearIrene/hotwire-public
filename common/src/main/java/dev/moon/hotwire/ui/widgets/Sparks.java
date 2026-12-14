package dev.moon.hotwire.ui.widgets;

import java.util.concurrent.ThreadLocalRandom;

public final class Sparks {
    private static final int MOST = 96;

    private static final float PER_PIXEL = 0.5f;
    private static final int MOST_AT_ONCE = 6;
    private static final float GRAVITY = 260;

    private static final float DRAG = 1.6f;
    private static final float SIZE = 1;

    private static final float STREAK = 0.035f;
    private static final float THINNEST = 0.45f;

    private static final float BACK = 1.9f;
    private static final float FORWARD = 0.7f;

    private static final float SPREAD = 1.1f;

    private final float[] x = new float[MOST];
    private final float[] y = new float[MOST];
    private final float[] vx = new float[MOST];
    private final float[] vy = new float[MOST];
    private final float[] age = new float[MOST];
    private final float[] life = new float[MOST];
    private int next;
    private float owed;
    private float lastReach = Float.NaN;
    private long lastNanos;

    public void paint(Canvas canvas, float reach, float top, float bottom, float alpha) {
        long now = System.nanoTime();
        float dt = this.lastNanos == 0 ? 0 : Math.min(0.1f, (now - this.lastNanos) / 1e9f);
        this.lastNanos = now;
        if (!Float.isNaN(this.lastReach) && reach > this.lastReach) {
            this.owed = Math.min(MOST_AT_ONCE, this.owed + (reach - this.lastReach) * PER_PIXEL);
            for (; this.owed >= 1; this.owed--) {
                ThreadLocalRandom random = ThreadLocalRandom.current();

                float pick = random.nextFloat() * 2 - 1;
                this.throwOne(reach - 1, top, bottom, (pick < 0 ? -BACK : FORWARD) * pick * pick);
            }
        }
        this.lastReach = reach;
        this.paintFlying(canvas, dt, alpha);
    }

    public void burst(float x0, float x1, float y, int count) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < count; i++) {
            float pick = random.nextFloat() * 2 - 1;
            this.throwOne(x0 + random.nextFloat() * (x1 - x0), y, y, pick * Math.abs(pick) * SPREAD);
        }
    }

    public void paint(Canvas canvas, float alpha) {
        long now = System.nanoTime();
        float dt = this.lastNanos == 0 ? 0 : Math.min(0.1f, (now - this.lastNanos) / 1e9f);
        this.lastNanos = now;
        this.paintFlying(canvas, dt, alpha);
    }

    private void paintFlying(Canvas canvas, float dt, float alpha) {
        float slowed = (float) Math.exp(-DRAG * dt);
        for (int at = 0; at < MOST; at++) {
            if (this.age[at] >= this.life[at]) {
                continue;
            }
            this.age[at] += dt;
            this.vx[at] *= slowed;
            this.vy[at] = this.vy[at] * slowed + GRAVITY * dt;
            this.x[at] += this.vx[at] * dt;
            this.y[at] += this.vy[at] * dt;
            float left = 1 - this.age[at] / this.life[at];
            if (left > 0) {
                this.paintOne(canvas, at, left, alpha);
            }
        }
    }

    private void paintOne(Canvas canvas, int at, float left, float alpha) {
        float vx = this.vx[at];
        float vy = this.vy[at];
        float speed = (float) Math.sqrt(vx * vx + vy * vy);
        float length = SIZE + speed * STREAK;

        float thick = Math.max(THINNEST, SIZE * (float) Math.sqrt(SIZE / length));
        float dx = speed > 0.01f ? vx / speed : 1;
        float dy = speed > 0.01f ? vy / speed : 0;
        float nx = -dy * thick / 2;
        float ny = dx * thick / 2;
        float headX = this.x[at] + dx * length / 2;
        float headY = this.y[at] + dy * length / 2;
        float tailX = this.x[at] - dx * length / 2;
        float tailY = this.y[at] - dy * length / 2;

        float shown = alpha * Math.min(1, left * 2);
        int ink = Colors.mix(Palette.ACCENT, Palette.TEXT, left);
        int head = Colors.fade(ink, shown);
        int tail = Colors.fade(ink, shown * 0.25f);
        canvas.fillQuad(tailX + nx, tailY + ny, headX + nx, headY + ny, headX - nx, headY - ny, tailX - nx,
                tailY - ny, tail, head, head, tail);
    }

    private void throwOne(float x, float top, float bottom, float angle) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int at = this.next;
        this.next = (this.next + 1) % MOST;
        this.x[at] = x;
        this.y[at] = top + random.nextFloat() * Math.max(0, bottom - top - SIZE);
        float speed = 35 + random.nextFloat() * 50;
        this.vx[at] = (float) Math.sin(angle) * speed;
        this.vy[at] = -(float) Math.cos(angle) * speed;
        this.age[at] = 0;
        this.life[at] = 0.55f + random.nextFloat() * 0.45f;
    }
}
