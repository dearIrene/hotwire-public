package dev.moon.hotwire.ui.notices;

import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.FrameClock;
import dev.moon.hotwire.ui.widgets.FrameTime;

public final class NoticeLayer {
    private static final long AWAY_NANOS = 250_000_000L;
    private final NoticeBar bar = new NoticeBar(null);
    private FrameClock clock = new FrameClock();
    private long drawnAt = -1;

    public NoticeLayer() {
        this.bar.hideActions();
    }

    public void draw(Canvas canvas, int width, int height, long nowNanos) {
        this.draw(canvas, width, height, 0, nowNanos);
    }

    public void draw(Canvas canvas, int width, int height, int topInset, long nowNanos) {
        if (this.drawnAt >= 0 && nowNanos - this.drawnAt > AWAY_NANOS) {
            this.clock = new FrameClock();
        }
        this.drawnAt = nowNanos;
        float dt = this.clock.tick(nowNanos);
        this.bar.setBounds(0, 0, width, height);
        this.bar.setTopInset(topInset);
        FrameTime.begin();
        try {
            this.bar.step(dt);
            this.bar.draw(canvas, 1);
        } finally {
            FrameTime.end();
        }
    }

    public boolean isEmpty() {
        return this.bar.isEmpty() && Notices.getShowing().isEmpty();
    }
}
