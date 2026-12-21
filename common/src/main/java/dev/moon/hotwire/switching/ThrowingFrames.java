package dev.moon.hotwire.switching;

public final class ThrowingFrames {
    private static final long LONGEST_NANOS = 10_000_000_000L;
    private long lastFrame = Long.MIN_VALUE;
    private long began;

    public boolean isTooLong(long frame, long now, boolean mayEnd) {
        if (mayEnd || frame != this.lastFrame + 1) {
            this.began = now;
        }
        this.lastFrame = frame;
        return now - this.began > LONGEST_NANOS;
    }
}
