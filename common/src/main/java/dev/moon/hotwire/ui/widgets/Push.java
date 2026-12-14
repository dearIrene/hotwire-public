package dev.moon.hotwire.ui.widgets;

import org.jspecify.annotations.Nullable;

public final class Push extends Part {
    public static final int HEIGHT = 20;
    private static final int PAD = 10;
    private static final int FACE_HOT = 0x24B48CFF;
    private static final String ARROW = "▾";
    private static final int ICON = 12;

    private final EasedValue hover = EasedValue.ofSpeed(16);

    private final EasedValue held = EasedValue.ofSpeed(25);
    private boolean down;

    private final Shapes.Wobble wobble = new Shapes.Wobble();
    private boolean still;
    private double dragX;
    private double dragY;
    private @Nullable String icon;
    private final Runnable action;
    private String label;
    private boolean lead;
    private boolean active = true;
    private boolean menu;
    private boolean solid;
    private int ink = Palette.ACCENT;
    private int pad = PAD;

    Push(String label, boolean lead, Runnable action) {
        this.label = label;
        this.lead = lead;
        this.action = action;
        this.height(HEIGHT);
    }

    public Push label(String label) {
        if (!label.equals(this.label)) {
            this.label = label;
            markChanged();
        }
        return this;
    }

    public Push lead(boolean lead) {
        this.lead = lead;
        return this;
    }

    public Push icon(String name) {
        this.icon = name;
        markChanged();
        return this;
    }

    public Push still() {
        this.still = true;
        return this;
    }

    public Push compact() {
        this.pad = 5;
        markChanged();
        return this;
    }

    public Push solid() {
        this.solid = true;
        return this;
    }

    public Push menu() {
        this.menu = true;
        return this;
    }

    public Push ink(int ink) {
        this.ink = ink;
        return this;
    }

    public Push active(boolean active) {
        this.active = active;
        return this;
    }

    public boolean press() {
        if (this.active && this.open()) {
            this.action.run();
        }
        return this.active && this.open();
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.hugWidth = this.icon != null ? HEIGHT
                : Math.max(HEIGHT, canvas.measureText(this.label) + (this.menu ? 4 : 2) * this.pad);
    }

    @Override
    public void step(float dt) {
        this.hover.to(this.active && this.isHovered() ? 1 : 0);
        this.hover.step(dt);

        this.down &= this.isHovered();
        this.held.to(this.down ? 1 : 0);
        this.held.step(dt);
        if (!this.down) {
            this.wobble.springBack(dt);
        }
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        canvas.pushShift(this.wobble.getX(), this.wobble.getY());
        this.paintFace(canvas, alpha);
        canvas.popShift();
    }

    private void paintFace(Canvas canvas, float alpha) {
        int x = this.getX();
        int y = this.getY();
        int w = this.getWidth();
        int h = this.getHeight();
        float hot = this.hover.getValue();
        int edge = Palette.HAIRLINE;
        int face = Colors.mix(Palette.PANEL, FACE_HOT, hot);
        int word = Palette.FAINT;
        if (this.active && this.lead) {
            edge = Colors.mix(this.ink, Palette.TEXT, hot * 0.25f);
            face = Colors.mix(Palette.PANEL, this.ink, 0.08f + hot * 0.1f);
            word = Colors.mix(this.ink, Palette.TEXT, hot * 0.3f);
        } else if (this.active) {
            edge = Colors.mix(Palette.outline(), Palette.ON, hot * 0.6f);
            word = Colors.mix(Palette.DIM, Palette.TEXT, hot);
        }
        if (this.solid) {
            canvas.fill(x, y, x + w, y + h, Colors.fade(Palette.BACKDROP | 0xFF000000, alpha));
        }
        Palette.outlinedFace(canvas, x, y, x + w, y + h, face, alpha);
        float in = this.held.getValue();
        Shapes.boxOutline(canvas, x + in, y + in, x + w - 1 - in, y + h - 1 - in, Colors.fade(edge, alpha));
        if (this.icon != null) {
            canvas.drawIcon(this.icon, x + (w - ICON) / 2, y + (h - ICON) / 2, ICON, Colors.fade(word, alpha));
            return;
        }
        if (this.menu) {
            int bright = Colors.fade(Colors.mix(Palette.TEXT, Palette.ON, hot), alpha);
            canvas.drawText(canvas.clip(this.label, w - 3 * PAD), x + PAD, y + (h - Text.HEIGHT) / 2, bright);
            canvas.drawText(ARROW, x + w - PAD - canvas.measureText(ARROW), y + (h - Text.HEIGHT) / 2, bright);
            return;
        }
        String shown = canvas.clip(this.label, w - 4);
        canvas.drawText(shown, x + (w - canvas.measureText(shown)) / 2, y + (h - Text.HEIGHT) / 2,
                Colors.fade(word, alpha));
    }

    @Override
    protected boolean onClick(double px, double py, int button) {
        this.down = this.active && button == 0;
        this.dragX = px;
        this.dragY = py;
        return true;
    }

    @Override
    public boolean keepsMenus() {
        return this.menu;
    }

    @Override
    public boolean onDrag(double px, double py, int button) {
        if (this.still || !this.down) {
            return false;
        }
        this.wobble.drag(px - this.dragX, py - this.dragY);
        this.dragX = px;
        this.dragY = py;
        return true;
    }

    @Override
    public boolean onRelease(double px, double py, int button) {
        boolean picked = this.down && button == 0 && this.contains(px, py);
        this.down = false;
        if (picked && this.active) {
            Clicks.play();
            this.action.run();
        }
        return true;
    }
}
