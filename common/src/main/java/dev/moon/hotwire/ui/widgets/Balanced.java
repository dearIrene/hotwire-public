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
        this.right.measure(canvas, room);
        this.middle.measure(canvas, room);

        int taken = this.middle.findWidth() + 2 * this.gap;
        this.start.measure(canvas, Math.max(0, room - this.right.findWidth() - taken));
        if (this.start.findWidth() + this.right.findWidth() + taken > room) {
            this.right.measure(canvas, Math.max(0, room - this.start.findWidth() - taken));
        }
        int side = Math.max(this.start.findWidth(), this.right.findWidth());
        this.hugWidth = 2 * (side + this.gap) + this.middle.findWidth();
        this.hugHeight = Math.max(this.middle.findHeight(), Math.max(this.start.findHeight(),
                this.right.findHeight()));
    }

    @Override
    protected void place(Canvas canvas) {
        int wide = this.getWidth();
        int left = this.start.findWidth();
        int end = this.right.findWidth();
        int side = Math.max(left, end);
        int least = this.middle.findWidth();
        int mid = Math.min(this.middle.getMost(), Math.max(least, wide - 2 * (side + this.gap)));
        int middleX = this.getX() + (wide - mid) / 2;
        if (wide - mid >= 2 * (side + this.gap)) {
            left = side;
            end = side;
        } else {
            int between = wide - left - end - 2 * this.gap;
            int missing = least / 2 - between;
            if (missing > 0 && left + end > 0) {
                int fromLeft = Math.min(left, Math.round(missing * (float) left / (left + end)));
                left -= fromLeft;
                end = Math.max(0, end - (missing - fromLeft));
            }
            mid = Math.max(0, wide - left - end - 2 * this.gap);
            middleX = this.getX() + left + this.gap;
        }
        int x = this.getX();
        int y = this.getY();
        int tall = this.getHeight();
        this.start.lay(canvas, x, y + (tall - this.start.findHeight()) / 2, left, this.start.findHeight());
        this.middle.lay(canvas, middleX, y + (tall - this.middle.findHeight()) / 2, mid,
                this.middle.findHeight());
        this.right.lay(canvas, x + wide - end, y + (tall - this.right.findHeight()) / 2, end,
                this.right.findHeight());
    }
}
