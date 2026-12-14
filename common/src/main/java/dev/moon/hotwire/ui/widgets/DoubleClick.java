package dev.moon.hotwire.ui.widgets;

import org.jspecify.annotations.Nullable;

public final class DoubleClick {
    private static final long WITHIN_NANOS = 350_000_000L;

    private @Nullable String last;
    private long at;

    public boolean isDouble(String id) {
        long now = System.nanoTime();
        boolean again = id.equals(this.last) && now - this.at < WITHIN_NANOS;
        this.last = again ? null : id;
        this.at = now;
        return again;
    }
}
