package dev.moon.hotwire.ui.widgets;

public final class SidePane extends Part {
    private final Part under;
    private final Drawer pane;

    public SidePane(Part under, Drawer pane) {
        this.under = this.add(under);
        this.pane = this.add(pane);
        this.grow(1);
    }

    public static Part room(Drawer pane) {
        return new Room(pane);
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.under.measure(canvas, room);
        this.pane.measure(canvas, room);
        this.hugWidth = this.under.findWidth();
        this.hugHeight = this.under.findHeight();
    }

    @Override
    protected void place(Canvas canvas) {
        this.under.lay(canvas, this.getX(), this.getY(), this.getWidth(), this.getHeight());
        int wide = Math.min(this.pane.findWidth(), this.getWidth());
        this.pane.lay(canvas, this.getX() + this.getWidth() - wide, this.getY(), wide, this.getHeight());
    }

    private static final class Room extends Part {
        private final Drawer pane;

        Room(Drawer pane) {
            this.pane = pane;
        }

        @Override
        public void measure(Canvas canvas, int room) {
            this.hugWidth = this.pane.findWidth();
            this.hugHeight = 0;
        }
    }
}
