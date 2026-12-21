package dev.moon.hotwire.ui.widgets;

public final class FrameTime {
    private static long frame;
    private static long pinned;

    private FrameTime() {
    }

    public static long now() {
        long at = frame;
        return at != 0 ? at : System.nanoTime();
    }

    public static void begin() {
        frame = pinned != 0 ? pinned : System.nanoTime();

        Element.setPage(null, 0, 0);
    }

    public static void end() {
        frame = 0;
    }

    public static void pin(long nanos) {
        pinned = nanos;
    }
}
