package dev.moon.hotwire.ui.widgets;

final class Balanced extends Part {
    private final Part start;
    private final Part middle;
    private final Part right;
    private final int gap;

    Balanced(Part left, Part middle, Part right, int gap) {
        this.start = this.add(left);
        this.middle = this.add(middle);
        this.right = this.add(right);
        this.gap = gap;
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.start.measure(canvas, room);
        this.right.measure(canvas, room);
        this.middle.measure(canvas, room);
        int side = Math.max(this.start.findWidth(), this.right.findWidth());
        this.hugWidth = 2 * (side + this.gap) + this.middle.findWidth();
        this.hugHeight = Math.max(this.middle.findHeight(), Math.max(this.start.findHeight(),
                this.right.findHeight()));
    }

    @Override
    protected void place(Canvas canvas) {
        int wide = this.getWidth();
        int side = Math.max(this.start.findWidth(), this.right.findWidth());
        int least = this.middle.findWidth();
        int mid = Math.min(this.middle.getMost(), Math.max(least, wide - 2 * (side + this.gap)));

        side = Math.max(0, Math.min(side, (wide - mid) / 2 - this.gap));
        int x = this.getX();
        int y = this.getY();
        int tall = this.getHeight();
        this.start.lay(canvas, x, y + (tall - this.start.findHeight()) / 2, side, this.start.findHeight());
        this.middle.lay(canvas, x + (wide - mid) / 2, y + (tall - this.middle.findHeight()) / 2, mid,
                this.middle.findHeight());
        this.right.lay(canvas, x + wide - side, y + (tall - this.right.findHeight()) / 2, side,
                this.right.findHeight());
    }
}
