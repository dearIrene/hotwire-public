package dev.moon.hotwire.ui.widgets;

final class Bar {
    private final EasedValue hot = EasedValue.ofSpeed(16);
    private final EasedValue pressed = EasedValue.ofSpeed(20);
    private boolean held;
    private double grab;

    boolean isHeld() {
        return this.held;
    }

    void step(float dt, boolean over) {
        this.hot.to(over || this.held ? 1 : 0);
        this.hot.step(dt);
        this.pressed.to(this.held ? 1 : 0);
        this.pressed.step(dt);
    }

    int findInk(float alpha) {
        int lit = Palette.textured ? Colors.mix(0xFF9A9A9A, 0xFFC6C6C6, this.hot.getValue())
                : Colors.mix(Palette.PANEL_EDGE, Palette.DIM, this.hot.getValue() * 0.6f);
        return Colors.fade(Colors.mix(lit, Palette.TEXT, this.pressed.getValue() * 0.5f), alpha);
    }

    void hold(double py, float top, int thumb) {
        this.held = true;
        this.grab = py >= top && py < top + thumb ? py - top : thumb / 2.0;
    }

    void letGo() {
        this.held = false;
    }

    float findPart(double py, int trackTop, int track, int thumb) {
        return (float) Math.clamp((py - trackTop - this.grab) / Math.max(1, track - thumb), 0, 1);
    }
}
