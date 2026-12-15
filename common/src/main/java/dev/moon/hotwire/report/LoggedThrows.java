package dev.moon.hotwire.report;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.jspecify.annotations.Nullable;

public final class LoggedThrows implements AutoCloseable {
    private static final String OURS = "dev.moon.hotwire";
    private final @Nullable Listener listener;

    private LoggedThrows(@Nullable Listener listener) {
        this.listener = listener;
    }

    public static LoggedThrows listen() {
        try {
            if (LogManager.getContext(false) instanceof LoggerContext context) {
                Listener made = new Listener();
                made.start();
                context.getConfiguration().getRootLogger().addAppender(made, Level.WARN, null);
                context.updateLoggers();
                return new LoggedThrows(made);
            }
        } catch (RuntimeException | LinkageError e) {
        }
        return new LoggedThrows(null);
    }

    public @Nullable Throwable getLast() {
        return this.listener == null ? null : this.listener.last;
    }

    @Override
    public void close() {
        if (this.listener == null) {
            return;
        }
        try {
            if (LogManager.getContext(false) instanceof LoggerContext context) {
                context.getConfiguration().getRootLogger().removeAppender(this.listener.getName());
                context.updateLoggers();
            }
            this.listener.stop();
        } catch (RuntimeException | LinkageError e) {
        }
    }

    private static final class Listener extends AbstractAppender {
        private volatile @Nullable Throwable last;

        Listener() {
            super("HotwireLoggedThrows@" + System.nanoTime(), null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            Throwable thrown = event.getThrown();
            if (thrown != null && !String.valueOf(event.getLoggerName()).startsWith(OURS)) {
                this.last = thrown;
            }
        }
    }
}
