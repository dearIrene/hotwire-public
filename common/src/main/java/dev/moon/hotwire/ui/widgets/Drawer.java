package dev.moon.hotwire.ui.widgets;

public final class Drawer extends Part {
    private final boolean down;
    private final Part inner;
    private int size;
    private final EasedValue open = EasedValue.ofSpeed(16);
    private int shown;
    private boolean plain;
    private boolean hugging;
    private boolean clipped;

    private int innerTall;

    private float laidOpen;
    private int tallShown;

    private static final int EDGE_ROOM = 4;

    Drawer(boolean down, Part inner, int size) {
        this.down = down;
        this.inner = this.add(inner);
        this.size = size;
        this.resize();
    }

    private float findOpenAsLaid() {
        boolean pending = this.down ? this.shown != this.getHeight() : this.shown != this.getWidth();
        return pending ? this.laidOpen : this.open.getValue();
    }

    float findExactWidth() {
        return this.down ? this.getWidth() : this.size * this.findOpenAsLaid();
    }

    float findExactHeight() {
        if (this.hugging) {
            return this.innerTall * this.findOpenAsLaid();
        }
        return this.down ? this.size * this.findOpenAsLaid() : this.getHeight();
    }

    public Drawer hug() {
        this.hugging = true;
        return this;
    }

    public Drawer plain() {
        this.plain = true;
        return this;
    }

    public void open(boolean open) {
        this.open.to(open ? 1 : 0);
    }

    public void setSize(int size) {
        if (size != this.size) {
            this.size = size;
            this.shown = -1;
            markChanged();
        }
    }

    public boolean isOpen() {
        return this.open.getTarget() > 0;
    }

    private void resize() {
        if (this.down) {
            this.height(this.shown);
        } else {
            this.width(this.shown);
        }
    }

    @Override
    public void step(float dt) {
        this.open.step(dt);
        int now = Math.round(this.size * this.open.getValue());
        if (now != this.shown) {
            this.shown = now;
            this.resize();
        }
        int tall = Math.round(this.innerTall * this.open.getValue());
        if (this.hugging && tall != this.tallShown) {
            this.tallShown = tall;
            markChanged();
        }
        boolean seen = now > 0 || this.open.getTarget() > 0;
        if (seen != this.isVisible()) {
            this.setVisible(seen);
            markChanged();
        }
        this.inner.setAlpha(this.open.getValue());
        if (now > 0) {
            super.step(dt);
        }
    }

    @Override
    public void measure(Canvas canvas, int room) {
        if (this.hugging) {
            this.inner.measure(canvas, room);
            if (this.inner.findWidth() != this.size) {
                this.size = this.inner.findWidth();
                this.shown = Math.round(this.size * this.open.getValue());
                this.resize();
            }
        }
        this.inner.measure(canvas, this.down ? room : this.size);
        this.hugWidth = this.inner.findWidth();
        this.hugHeight = this.inner.findHeight();
        if (this.hugging) {
            this.innerTall = this.hugHeight;
            this.tallShown = Math.round(this.innerTall * this.open.getValue());
            this.hugHeight = this.tallShown;
        }
    }

    @Override
    protected void place(Canvas canvas) {
        this.laidOpen = this.open.getValue();
        if (this.hugging) {
            this.inner.lay(canvas, this.getX(), this.getY() + (this.getHeight() - this.innerTall) / 2, this.size,
                    this.innerTall);
            return;
        }
        this.inner.lay(canvas, this.getX(), this.getY(), this.down ? this.getWidth() : this.size,
                this.down ? this.size : this.getHeight());
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        if (this.down && !this.plain && this.shown > 0) {
            Shapes.shadeOverList(canvas, this.getX(), this.getY(), this.getX() + this.getWidth(),
                    this.getY() + this.getHeight(), alpha * this.open.getValue());
        }
        this.clipped = this.open.getValue() < 0.999f;
        if (!this.clipped) {
            return;
        }
        int x = this.getX();
        int y = this.getY();
        int spare = this.down ? 0 : EDGE_ROOM;
        int across = this.down ? EDGE_ROOM : 0;
        canvas.pushClip(x - across, y - spare, x + this.getWidth() + across, y + this.getHeight() + spare);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        if (this.clipped) {
            canvas.popClip();
        }
    }
}
