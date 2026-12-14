package dev.moon.hotwire.ui.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

public final class Deck extends Part {
    private static final float SPEED = 12;

    private static LongSupplier clock = System::nanoTime;

    private final List<Part> pages = new ArrayList<>();

    private float moved = 1;
    private long turnedAt;
    private int at;

    private int from = -1;

    private float fromStart;

    private int way = 1;

    public static void useClock(LongSupplier time) {
        clock = time;
    }

    Deck(Part... pages) {
        for (Part page : pages) {
            this.pages.add(this.add(page));
            page.setVisible(this.pages.size() == 1);
        }
        this.grow(1);
    }

    public void turnTo(int index) {
        this.turnTo(index, index >= this.at);
    }

    public void turnTo(int index, boolean down) {
        if (index == this.at) {
            return;
        }
        if (this.from >= 0) {
            this.pages.get(this.from).setLift(0);
        }
        Part leaving = this.pages.get(this.at);
        this.fromStart = this.findEntering();
        leaving.setVisible(false);
        this.from = this.at;
        this.at = index;
        this.way = down ? 1 : -1;
        Part page = this.pages.get(index);
        page.setVisible(true);
        this.moved = 0;
        this.turnedAt = clock.getAsLong();
        this.placeTurn(page);
        markChanged();
    }

    public int getAt() {
        return this.at;
    }

    private float findEntering() {
        return this.from < 0 ? 0 : this.way * this.getHeight() * (1 - this.moved);
    }

    private float findLeaving() {
        float gone = -this.way * this.getHeight();
        return this.fromStart + (gone - this.fromStart) * this.moved;
    }

    private void placeTurn(Part page) {
        page.setLift(this.findEntering());
    }

    @Override
    public void step(float dt) {
        float entering = this.findEntering();
        if (this.from >= 0) {
            this.moved = EasedValue.computeFactor(SPEED, (clock.getAsLong() - this.turnedAt) / 1e9f);
        }
        Part page = this.pages.get(this.at);
        if (this.from >= 0 && this.moved > 0.999f) {
            this.moved = 1;
            this.pages.get(this.from).setLift(0);
            this.from = -1;
        }
        if (this.from >= 0) {
            this.pages.get(this.from).step(dt);
        }
        this.placeTurn(page);

        Starfield.drift(this.findEntering() - entering);
        page.step(dt);
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        if (this.from < 0) {
            return;
        }
        int x = this.getX();
        int y = this.getY();

        canvas.pushClip(x, y, x + this.getWidth(), y + this.getHeight());

        Part leaving = this.pages.get(this.from);
        leaving.setLift(this.findLeaving());
        leaving.setVisible(true);
        leaving.draw(canvas, alpha);
        leaving.setVisible(false);
    }

    @Override
    protected void paintOver(Canvas canvas, float alpha) {
        if (this.from >= 0) {
            canvas.popClip();
        }
    }

    @Override
    public void measure(Canvas canvas, int room) {
        Part page = this.pages.get(this.at);
        page.measure(canvas, room);
        this.hugWidth = page.findWidth();
        this.hugHeight = page.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.pages.get(this.at).lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
    }
}
