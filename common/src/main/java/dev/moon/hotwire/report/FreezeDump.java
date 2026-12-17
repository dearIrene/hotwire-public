package dev.moon.hotwire.report;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.redefine.LoadedClassBytes;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.telemetry.UnclosedGame;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadInfo;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FreezeDump {
    public static final String FILE = "last-freeze.txt";
    public static final String PAUSE_FILE = "last-pause.txt";
    private static final Logger LOGGER = LoggerFactory.getLogger(FreezeDump.class);
    private static final long LOOK_EVERY_MS = 5_000;
    private static final long FROZEN_AFTER_MS = 30_000;
    private static final Duration RECENT = Duration.ofDays(1);

    private static final long AFTER_SWITCH_MS = 180_000;
    private static final int STUCK_LOOKS = 3;

    private static final Set<String> DRIVER_WAITS = Set.of("nglClientWaitSync", "glClientWaitSync", "glFinish",
            "nvkWaitForFences", "vkWaitForFences", "nvkQueueWaitIdle", "vkQueueWaitIdle", "nvkDeviceWaitIdle",
            "vkDeviceWaitIdle");
    private static final String RENDER_THREAD = "Render thread";

    private static final String FUTURE = "java.util.concurrent.CompletableFuture";

    private static final int MOST_WORKERS = 3;
    private static volatile long switchEnded;
    private static volatile boolean underWay;
    private static volatile String lastSwitch = "an add or an update";

    private static volatile WeakReference<Thread> switchThread = new WeakReference<>(null);

    private static @Nullable Pause pause;
    private static @Nullable Path folder;
    private static boolean closing;

    private static boolean dumped;

    private static volatile Runnable saveWorld = () -> { };
    private static final long SAVE_WAIT_MS = 30_000;

    private record Pause(@Nullable ThreadFrames threads, String where, boolean hotwires, boolean noted, long usedMb,
            long maxMb, Map<String, Integer> held, Set<String> stopping) {
    }

    private FreezeDump() {
    }

    public static void saveWorldWith(Runnable save) {
        saveWorld = save;
    }

    private static void saveBeforeHalt() {
        Thread save = new Thread(() -> {
            try {
                saveWorld.run();
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] the world could not be saved before the game is ended", e);
            }
        }, "hotwire-freeze-save");
        save.setDaemon(true);
        save.start();
        try {
            save.join(SAVE_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void start(Path logs) {
        folder = logs;
        Thread watch = new Thread(() -> watch(logs), "hotwire-freeze-watch");
        watch.setDaemon(true);
        watch.start();
    }

    public static void onSwitchEnded() {
        switchEnded = System.nanoTime();
        underWay = false;
    }

    public static void onSwitchBegun(String what) {
        lastSwitch = what;
        underWay = true;
        switchThread = new WeakReference<>(Thread.currentThread());
    }

    private static String describe(ThreadInfo[] threads) {
        long ended = switchEnded;
        String switched = "Hotwire changed no mod this session.";
        if (underWay || Games.getNow().isGamePaused()) {
            switched = "A switch of Hotwire's was under way: " + lastSwitch + ".";
        } else if (ended != 0) {
            switched = "Hotwire's last switch (" + lastSwitch + ") ended " + (System.nanoTime() - ended) / 1_000_000_000
                    + " s before.";
        }
        for (ThreadInfo thread : threads) {
            if (thread.getThreadName().equals(RENDER_THREAD)) {
                return switched + "\n" + FreezeBlame.describeStuck(thread.getStackTrace()) + "\n";
            }
        }

        return switched + "\nThe game's own thread has ended: the game died as it started or is closing, and other"
                + " threads keep it open.\n";
    }

    public static synchronized void stop() {
        closing = true;
        endFreeze(0, 0);
    }

    private static synchronized void endFreeze(long pauseMillis, long gcMillis) {
        String writes = LoadedClassBytes.describeWrites();
        if (!dumped || folder == null) {
            return;
        }
        dumped = false;
        Pause ended = pause;
        pause = null;
        Telemetry.setStuck(null);
        try {
            AtomicFiles.moveInto(folder.resolve(FILE), folder.resolve(PAUSE_FILE));
            LOGGER.info("[Hotwire] the game went on after the pause: no freeze");
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the dump of a pause the game came back from could not be moved", e);
        }
        if (ended == null) {
            return;
        }

        if (ended.noted()) {
            Telemetry.did("freeze", List.of(ended.where()), closing ? "closed" : "recovered", pauseMillis);
        }
        if (closing || !isTold(ended.hotwires(), pauseMillis, gcMillis)) {
            return;
        }
        LOGGER.warn("[Hotwire] the game drew nothing for {} s, {} s of it collecting garbage, with {} of {} MB of"
                + " memory in use, threads of off mods waiting for their on: {}, and the own stop of {} running; the"
                + " game's thread stood in {}{}", pauseMillis / 1000, gcMillis / 1000, ended.usedMb(), ended.maxMb(),
                ended.held(), ended.stopping(), ended.where(),
                new Telemetry.Plain(describeStart(pauseMillis) + writes), ended.threads());
    }

    static String describeStart(long pauseMillis) {
        long ended = StartTimes.findMark("Hotwire's engine start ends");
        long began = StartTimes.findMark("Hotwire's engine start begins");
        long now = ManagementFactory.getRuntimeMXBean().getUptime();
        boolean during = began >= 0 && (ended < 0 || ended >= now - pauseMillis - LOOK_EVERY_MS);

        long into = (began - (now - pauseMillis)) / 1000;
        return during ? "; the engine start began " + (into >= 0 ? into + " s into the pause" : -into + " s before it")
                + "; the start's slowest steps: " + StartTimes.describeSlowest(6) : "";
    }

    static boolean isTold(boolean hotwires, long pauseMillis, long gcMillis) {
        return hotwires || gcMillis * 2 >= pauseMillis;
    }

    private static long countGcMillis(List<GarbageCollectorMXBean> collectors) {
        long total = 0;
        for (GarbageCollectorMXBean collector : collectors) {
            String name = collector.getName();
            if (!name.contains("Concurrent") && !name.contains("Cycles")) {
                total += Math.max(0, collector.getCollectionTime());
            }
        }
        return total;
    }

    public static boolean isRecent(Path file) {
        try {
            return Files.isRegularFile(file)
                    && Files.getLastModifiedTime(file).toInstant().isAfter(Instant.now().minus(RECENT));
        } catch (IOException e) {
            return false;
        }
    }

    private static void watch(Path logs) {
        List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
        long frames = Games.getNow().countFrames();
        long since = System.nanoTime();
        long gcAtFrame = countGcMillis(collectors);
        int stuck = 0;
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(LOOK_EVERY_MS);
                long now = Games.getNow().countFrames();

                if (now != frames || !StartWatch.isReached()) {
                    long gcNow = countGcMillis(collectors);
                    endFreeze((System.nanoTime() - since) / 1_000_000, gcNow - gcAtFrame);
                    frames = now;
                    since = System.nanoTime();
                    gcAtFrame = gcNow;
                    stuck = 0;
                    continue;
                }
                String waits = findWaitOnDriver();
                stuck = waits != null ? stuck + 1 : 0;
                if (waits != null && stuck >= STUCK_LOOKS) {
                    long frozen = (System.nanoTime() - since) / 1_000_000;
                    write(logs.resolve(FILE), "The graphics driver stopped answering after a switch, and Hotwire"
                            + " ended the game to give the desktop back", frozen);

                    Telemetry.did("halt", List.of(waits), "driver", frozen);
                    UnclosedGame.writeNow();
                    saveBeforeHalt();
                    Runtime.getRuntime().halt(1);
                }
                if ((System.nanoTime() - since) / 1_000_000 >= FROZEN_AFTER_MS) {
                    write(logs.resolve(FILE), "No frame for " + FROZEN_AFTER_MS / 1000 + " s",
                            (System.nanoTime() - since) / 1_000_000);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static @Nullable String findWaitOnDriver() {
        long ended = switchEnded;
        boolean shortlyAfter = ended != 0 && (System.nanoTime() - ended) / 1_000_000 <= AFTER_SWITCH_MS;
        if (closing || Games.getNow().isGamePaused() || !(underWay || shortlyAfter)) {
            return null;
        }
        for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(false, false)) {
            if (thread.getThreadName().equals(RENDER_THREAD)) {
                return findDriverWait(thread.getStackTrace());
            }
        }
        return null;
    }

    static @Nullable String findDriverWait(StackTraceElement[] stack) {
        for (int at = 0; at < Math.min(2, stack.length); at++) {
            if ((stack[at].getClassName().startsWith("org.lwjgl.opengl.")
                    || stack[at].getClassName().startsWith("org.lwjgl.vulkan."))
                    && DRIVER_WAITS.contains(stack[at].getMethodName())) {
                return stack[at].getClassName() + "." + stack[at].getMethodName();
            }
        }
        return null;
    }

    private static @Nullable ThreadFrames findStuck(ThreadInfo[] threads) {
        ThreadInfo render = null;
        for (ThreadInfo thread : threads) {
            if (thread.getThreadName().equals(RENDER_THREAD)) {
                render = thread;
            }
        }
        if (render == null) {
            return null;
        }
        long other = render.getLockOwnerId();
        Thread switching = switchThread.get();
        if (other < 0 && switching != null && (underWay || Games.getNow().isGamePaused())) {
            other = switching.threadId();
        }
        ThreadFrames waitedOn = null;
        for (ThreadInfo thread : threads) {
            if (other >= 0 && thread.getThreadId() == other && other != render.getThreadId()) {
                waitedOn = new ThreadFrames(thread.getStackTrace(), null);
            }
        }
        if (other < 0 && isFutureWait(render.getStackTrace())) {
            waitedOn = findBusyWorkers(threads);
        }
        return new ThreadFrames(render.getStackTrace(), waitedOn);
    }

    private static boolean isFutureWait(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (frame.getClassName().equals(FUTURE)) {
                return true;
            }
        }
        return false;
    }

    static @Nullable ThreadFrames findBusyWorkers(ThreadInfo[] threads) {
        List<StackTraceElement[]> busy = new ArrayList<>();
        for (ThreadInfo thread : threads) {
            StackTraceElement[] stack = thread.getStackTrace();
            String name = thread.getThreadName();
            if ((name.startsWith("ForkJoinPool") || name.startsWith("Worker-")) && Arrays.stream(stack)
                    .anyMatch(frame -> !frame.getClassName().startsWith("java.")
                            && !frame.getClassName().startsWith("jdk."))) {
                if (FreezeBlame.isInHotwire(stack)) {
                    busy.addFirst(stack);
                } else {
                    busy.add(stack);
                }
            }
        }
        return ThreadFrames.chain(busy.subList(0, Math.min(busy.size(), MOST_WORKERS)));
    }

    private static boolean isHotwires(@Nullable ThreadFrames threads) {
        long ended = switchEnded;
        boolean shortlyAfter = ended != 0 && (System.nanoTime() - ended) / 1_000_000 <= AFTER_SWITCH_MS;
        if (underWay || Games.getNow().isGamePaused() || shortlyAfter) {
            return true;
        }
        Throwable waitedOn = threads == null ? null : threads.getCause();
        return threads != null && (FreezeBlame.isInHotwire(threads.getStackTrace())
                || (waitedOn != null && FreezeBlame.isInHotwire(waitedOn.getStackTrace())));
    }

    private static synchronized void write(Path file, String heading, long pauseMillis) {
        if (dumped || closing) {
            return;
        }
        dumped = true;
        ThreadInfo[] threads = ManagementFactory.getThreadMXBean().dumpAllThreads(true, true);
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        ThreadFrames stuck = findStuck(threads);
        String where = stuck == null ? "" : stuck.getGroup();
        boolean hotwires = isHotwires(stuck);
        boolean noted = hotwires || UnclosedGame.isKept();
        Map<String, Integer> held = Tripwire.findWaiting();
        Set<String> stopping = Tripwire.findStopping();
        pause = new Pause(stuck, where, hotwires, noted, heap.getUsed() >> 20, heap.getMax() >> 20, held, stopping);
        StringBuilder out = new StringBuilder(heading + ", at " + Instant.now() + "\n" + describe(threads)
                + "Memory in use: " + (heap.getUsed() >> 20) + " of " + (heap.getMax() >> 20) + " MB.\n"
                + "Threads of off mods waiting for their on: " + held + "\n"
                + "Mods whose own stop runs: " + stopping + "\n\n");
        for (ThreadInfo thread : threads) {
            out.append('"').append(thread.getThreadName()).append("\" ").append(thread.getThreadState()).append('\n');
            for (StackTraceElement frame : thread.getStackTrace()) {
                out.append("    at ").append(frame).append('\n');
            }
            out.append('\n');
        }
        try {
            Files.createDirectories(file.getParent());
            AtomicFiles.writeString(file, out.toString());
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the freeze could not be written down", e);
        }

        Telemetry.setStuck(stuck);
        if (noted) {
            Telemetry.did("freeze", List.of(where), "stuck", pauseMillis);
        }
        LOGGER.info("[Hotwire] {}; what the game's threads were doing is in {}", heading, file.getFileName());
    }
}
