package dev.moon.hotwire.telemetry;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class UnclosedGame {
    private static final long SETTLE_MILLIS = 1000;

    private static volatile long windowMillis = 10 * 60 * 1000;
    private static volatile long lastDone;
    private static final AtomicBoolean WAITING = new AtomicBoolean();
    private static volatile @Nullable Path file;
    private static volatile boolean begun;
    private static volatile @Nullable ScheduledExecutorService writer;

    private UnclosedGame() {
    }

    public static void start(Path kept, Consumer<String> to) {
        try {
            if (Files.exists(kept)) {
                String event = Files.readString(kept, StandardCharsets.UTF_8);
                Files.delete(kept);
                if (!event.isBlank()) {
                    to.accept(event.strip());
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        file = kept;
        Runtime.getRuntime().addShutdownHook(new Thread(UnclosedGame::close, "hotwire-unclosed-close"));
    }

    static void begin() {
        begun = true;
        lastDone = System.nanoTime();
        touch();
        ScheduledExecutorService now = writer;
        if (now != null) {
            ScheduledFuture<?> unused = now.schedule(UnclosedGame::expire, windowMillis, TimeUnit.MILLISECONDS);
        }
    }

    private static void expire() {
        if (!begun || System.nanoTime() - lastDone < TimeUnit.MILLISECONDS.toNanos(windowMillis)) {
            return;
        }
        begun = false;
        Path kept = file;
        try {
            if (kept != null) {
                Files.deleteIfExists(kept);
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    public static boolean isKept() {
        return begun;
    }

    public static void writeNow() {
        write();
    }

    static void setWindowForTest(long millis) {
        windowMillis = millis;
    }

    static void touch() {
        if (!begun || file == null || !WAITING.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService now = writer;
        if (now == null) {
            synchronized (UnclosedGame.class) {
                now = writer;
                if (now == null) {
                    ScheduledThreadPoolExecutor made = new ScheduledThreadPoolExecutor(1, work -> {
                        Thread thread = new Thread(work, "hotwire-unclosed");
                        thread.setDaemon(true);
                        return thread;
                    });
                    writer = made;
                    now = made;
                }
            }
        }

        ScheduledFuture<?> unused = now.schedule(UnclosedGame::write, SETTLE_MILLIS, TimeUnit.MILLISECONDS);
    }

    static void writeAfter(long millis) {
        ScheduledExecutorService now = writer;
        if (now != null && begun) {
            ScheduledFuture<?> unused = now.schedule(UnclosedGame::write, millis, TimeUnit.MILLISECONDS);
        }
    }

    private static void write() {
        WAITING.set(false);
        if (!begun) {
            return;
        }
        Path kept = file;
        String event = Telemetry.writeUnclosed();
        if (kept == null) {
            return;
        }
        try {
            if (event == null) {
                Files.deleteIfExists(kept);
                return;
            }

            AtomicFiles.writeUnforced(kept, event);
        } catch (IOException | RuntimeException e) {
        }
    }

    static void close() {
        begun = false;
        Path kept = file;
        file = null;
        try {
            if (kept != null) {
                Files.deleteIfExists(kept);
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    static void reset() {
        begun = false;
        file = null;
        WAITING.set(false);
    }
}
