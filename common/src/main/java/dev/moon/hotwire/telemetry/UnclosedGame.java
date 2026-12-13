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
    static final String ENDED = "ended without closing, ";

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
                String left = findLeftBehind(kept.toAbsolutePath().getParent().getParent(),
                        Files.getLastModifiedTime(kept).toMillis());
                Files.delete(kept);
                if (!event.isBlank()) {
                    String said = ENDED.substring(0, ENDED.length() - 2) + " (" + left + "),";
                    to.accept(left.isEmpty() ? event.strip() : event.strip().replace(ENDED, said));
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        file = kept;
        Runtime.getRuntime().addShutdownHook(new Thread(UnclosedGame::close, "hotwire-unclosed-close"));
    }

    static String findLeftBehind(Path gameDir, long since) {
        String nativeIn = null;
        boolean report = false;
        try (java.util.stream.Stream<Path> files = Files.list(gameDir)) {
            for (Path one : (Iterable<Path>) files::iterator) {
                String name = one.getFileName().toString();
                if (name.startsWith("hs_err_pid") && name.endsWith(".log") && isNewer(one, since)) {
                    nativeIn = findProblematicLibrary(Files.readAllLines(one, StandardCharsets.ISO_8859_1));
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        try (java.util.stream.Stream<Path> files = Files.list(gameDir.resolve("crash-reports"))) {
            report = files.anyMatch(one -> one.getFileName().toString().startsWith("crash-") && isNewer(one, since));
        } catch (IOException | RuntimeException e) {
        }
        if (nativeIn != null) {
            return "native crash in " + nativeIn;
        }
        return report ? "with a crash report" : "";
    }

    private static boolean isNewer(Path file, long since) {
        try {
            return Files.getLastModifiedTime(file).toMillis() >= since;
        } catch (IOException e) {
            return false;
        }
    }

    static String findProblematicLibrary(java.util.List<String> lines) {
        for (int at = 0; at + 1 < lines.size(); at++) {
            if (lines.get(at).startsWith("# Problematic frame:")) {
                String frame = lines.get(at + 1);
                int open = frame.indexOf('[');
                if (open < 0) {
                    return frame.startsWith("# J") ? "compiled Java code" : "unknown code";
                }
                String inside = frame.substring(open + 1);
                int end = inside.length();
                for (char stop : new char[] {'+', ']', ' '}) {
                    int found = inside.indexOf(stop);
                    if (found >= 0 && found < end) {
                        end = found;
                    }
                }
                String library = inside.substring(0, end);
                return library.substring(Math.max(library.lastIndexOf('/'), library.lastIndexOf('\\')) + 1);
            }
        }
        return "unknown code";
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

    private static synchronized void expire() {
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

    private static synchronized void write() {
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

    static synchronized void close() {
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
