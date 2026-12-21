package dev.moon.hotwire.ui.widgets;

import org.jspecify.annotations.Nullable;

public final class HoverMark implements Rows.Under {
    private final Rows<?> rows;
    private final EasedValue x = EasedValue.ofSpeed(20);
    private final EasedValue y = EasedValue.ofSpeed(20);
    private final EasedValue wide = EasedValue.ofSpeed(20);
    private final EasedValue tall = EasedValue.ofSpeed(20);
    private final EasedValue shown = EasedValue.ofSpeed(14);
    private final FrameClock clock = new FrameClock();
    private @Nullable Part pointed;

    private boolean told;

    public HoverMark(Rows<?> rows) {
        this.rows = rows;
    }

    public void note(Part card) {
        if (card.isHovered()) {
            this.pointed = card;
        }
    }

    public void point(@Nullable Part card) {
        this.pointed = card;
        this.told = true;
    }

    @Override
    public void paint(Canvas canvas, float alpha, float scrolled) {
        Part at = this.pointed;
        boolean told = this.told;

        if (!Element.isGlowing()) {
            this.pointed = null;
            this.told = false;
        }
        boolean live = at != null && (told || at.isHovered()) && at.isVisible();
        if (at != null && live) {
            float top = at.getY() + this.rows.getScrolledRounded();
            if (this.shown.getValue() < 0.05f) {
                this.x.snap(at.getX());
                this.y.snap(top);
                this.wide.snap(at.getWidth());
                this.tall.snap(at.getHeight());
            }
            this.x.to(at.getX());
            this.y.to(top);
            this.wide.to(at.getWidth());
            this.tall.to(at.getHeight());
        }
        this.shown.to(live ? 1 : 0);
        float dt = this.clock.tick(FrameTime.now());
        this.x.step(dt);
        this.y.step(dt);
        this.wide.step(dt);
        this.tall.step(dt);
        this.shown.step(dt);
        if (Palette.textured) {
            return;
        }
        int left = Math.round(this.x.getValue());
        int top = Math.round(this.y.getValue() - scrolled);
        int right = Math.round(this.x.getValue() + this.wide.getValue());
        int bottom = top + Math.round(this.tall.getValue());
        float in = alpha * this.shown.getValue();
        canvas.fill(left, top, right, bottom, Colors.fade(Palette.HAIRLINE, in));
        Palette.stars(canvas, left, top, right, bottom, in);
    }
}
