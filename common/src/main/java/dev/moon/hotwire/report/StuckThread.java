package dev.moon.hotwire.report;

import dev.moon.hotwire.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

public final class StuckThread extends Throwable implements Telemetry.Grouped {
    private static final long serialVersionUID = 1L;
    private final String group;

    StuckThread(StackTraceElement[] frames, @Nullable StuckThread waitedOn) {
        super(null, waitedOn, false, true);
        this.setStackTrace(frames);
        this.group = FreezeBlame.findWhere(frames);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }

    @Override
    public String getGroup() {
        return this.group;
    }
}
