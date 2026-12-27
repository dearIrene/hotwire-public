package dev.moon.hotwire.engine;

import dev.moon.hotwire.report.ThreadFrames;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.telemetry.UnclosedGame;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CloseGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(CloseGuard.class);
    private static final Duration CLOSING = Duration.ofSeconds(10);
    private static final Duration QUIET = Duration.ofSeconds(3);
    private static final Duration LONGEST = Duration.ofSeconds(60);

    private static volatile boolean begun;

    private CloseGuard() {
    }

    public static boolean isBegun() {
        return begun;
    }

    public static void begin() {
        begun = true;
    }

    public static void watch(Thread closing, boolean someOff) {
        begun = true;

        if (UnclosedGame.isKept()) {
            Telemetry.did("close", List.of(), "begun", 0);

            UnclosedGame.writeNow();
        }
        Thread.ofPlatform().name("hotwire-close").daemon().start(() -> {
            try {
                long began = System.nanoTime();
                long lastBusy = began;
                while (closing.isAlive() && !isDestroying()) {
                    long now = System.nanoTime();
                    boolean saving = isServerRunning();
                    if (closing.getState() == Thread.State.RUNNABLE || saving) {
                        lastBusy = now;
                    }
                    if (isGivenUp(now - began, now - lastBusy, saving)) {
                        break;
                    }
                    Thread.sleep(100);
                }
                if (!closing.isAlive() || isDestroying()) {
                    Thread.sleep(QUIET);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            long own = Thread.currentThread().threadId();
            List<String> holding = findThreads().stream()
                    .filter(thread -> !thread.isDaemon() && thread.getThreadId() != own
                            && !thread.getThreadName().equals("DestroyJavaVM"))
                    .map(ThreadInfo::getThreadName).toList();
            if (!someOff) {
                if (closing.isAlive() || !holding.isEmpty()) {
                    Map<Thread, StackTraceElement[]> holders = findHolders(closing);
                    if (isOwnHolding(holders)) {
                        LOGGER.warn("[Hotwire] the game's close has not ended; what holds it: {}", describe(holders),
                                findHolding(closing, holders));
                    } else {
                        LOGGER.info("[Hotwire] the game's close has not ended, held by other mods' threads: {}",
                                describe(holders));
                    }
                }
                return;
            }
            if (!holding.isEmpty()) {
                LOGGER.info("[Hotwire] The game closed with mods off, and threads still kept it open: {}; it ends now,"
                        + " as those mods' own shutdown would have ended them", holding);
                Runtime.getRuntime().exit(0);
            }
        });
    }

    private static Map<Thread, StackTraceElement[]> findHolders(Thread closing) {
        Map<Thread, StackTraceElement[]> holders = new HashMap<>(Thread.getAllStackTraces());
        holders.keySet().removeIf(thread -> !thread.isAlive() || !(thread.equals(closing) || (!thread.isDaemon()
                && !thread.getName().equals("DestroyJavaVM") && !thread.equals(Thread.currentThread()))));
        return holders;
    }

    public static boolean isOfNoMod(ThreadFrames holders) {
        for (Throwable thread = holders; thread != null; thread = thread.getCause()) {
            List<StackTraceElement> own = Arrays.stream(thread.getStackTrace())
                    .filter(frame -> !isJdks(frame.getModuleName())).toList();
            if (own.isEmpty() || !own.stream().allMatch(frame -> "app".equals(frame.getClassLoaderName())
                    && !frame.getClassName().startsWith("dev.moon.hotwire."))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isJdks(@Nullable String module) {
        return module != null && (module.startsWith("java.") || module.startsWith("jdk."));
    }

    private static boolean isOwnHolding(Map<Thread, StackTraceElement[]> holders) {
        return holders.values().stream().anyMatch(CloseGuard::hasOwnFrame);
    }

    static boolean hasOwnFrame(StackTraceElement[] frames) {
        for (int at = 0; at < Math.min(12, frames.length); at++) {
            if (frames[at].getClassName().startsWith("dev.moon.hotwire.")) {
                return true;
            }
        }
        return false;
    }

    private static String describe(Map<Thread, StackTraceElement[]> holders) {
        StringBuilder out = new StringBuilder();
        holders.forEach((thread, frames) -> {
            out.append("\n  ").append(thread.getName()).append(' ').append(thread.getState());
            for (int at = 0; at < Math.min(8, frames.length); at++) {
                out.append("\n      ").append(frames[at]);
            }
        });
        return out.toString();
    }

    public static @Nullable ThreadFrames findHolding(Thread closing) {
        return findHolding(closing, findHolders(closing));
    }

    private static @Nullable ThreadFrames findHolding(Thread closing, Map<Thread, StackTraceElement[]> holders) {
        Map<String, StackTraceElement[]> others = new TreeMap<>();
        List<StackTraceElement[]> stacks = new ArrayList<>();
        holders.forEach((thread, frames) -> {
            if (thread.equals(closing)) {
                List<StackTraceElement[]> waited = ThreadFrames.findWaitStacks(thread.getName());
                stacks.addAll(0, waited.isEmpty() ? List.<StackTraceElement[]>of(frames) : waited);
            } else {
                others.put(thread.getName() + "#" + thread.threadId(), frames);
            }
        });
        stacks.addAll(others.values());
        return ThreadFrames.chain(stacks);
    }

    static boolean isGivenUp(long waited, long quiet, boolean saving) {
        return !saving && (waited > LONGEST.toNanos() || (waited > CLOSING.toNanos() && quiet > QUIET.toNanos()));
    }

    private static boolean isServerRunning() {
        return findThreads().stream().anyMatch(thread -> thread.getThreadName().equals("Server thread"));
    }

    private static boolean isDestroying() {
        return findThreads().stream().anyMatch(thread -> thread.getThreadName().equals("DestroyJavaVM"));
    }

    private static List<ThreadInfo> findThreads() {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        return Arrays.stream(threads.getThreadInfo(threads.getAllThreadIds(), 0)).filter(Objects::nonNull).toList();
    }
}
