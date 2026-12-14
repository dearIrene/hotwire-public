package dev.moon.hotwire.ui.widgets;

public final class BackArrow extends Part {
    private static final int SIDE = 9;

    private final Runnable action;
    private final EasedValue hot = EasedValue.ofSpeed(20);

    public BackArrow(Runnable action) {
        this.action = action;
        this.width(SIDE + 4).height(SIDE + 4);
    }

    @Override
    public void step(float dt) {
        this.hot.to(this.isHovered() ? 1 : 0);
        this.hot.step(dt);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        int ink = Colors.fade(Colors.mix(Palette.FAINT, Palette.TEXT, this.hot.getValue()), alpha);
        int shadow = (Colors.mix(0xFF000000, ink, 0.25f) & 0xFFFFFF) | (ink & 0xFF000000);
        int left = this.getX() + 2;
        int top = this.getY() + 2;
        paintArrow(canvas, left + 1, top + 1, shadow);
        paintArrow(canvas, left, top, ink);
    }

    private static void paintArrow(Canvas canvas, int left, int top, int ink) {
        int middle = top + SIDE / 2;
        canvas.fill(left, middle, left + SIDE, middle + 1, ink);
        for (int i = 1; i <= SIDE / 2; i++) {
            canvas.fill(left + i, middle - i, left + i + 1, middle - i + 1, ink);
            canvas.fill(left + i, middle + i, left + i + 1, middle + i + 1, ink);
        }
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        if (button == 0) {
            Clicks.play();
            this.action.run();
        }
        return true;
    }
}
