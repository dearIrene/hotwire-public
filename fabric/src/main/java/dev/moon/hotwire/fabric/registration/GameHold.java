package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.CloseGuard;
import dev.moon.hotwire.fabric.CrashReports;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.ModViews;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.screen.HoldFrame;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.RegistrationJournal;
import dev.moon.hotwire.report.ThreadFrames;
import dev.moon.hotwire.telemetry.Telemetry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GameHold {
    private static final Logger LOGGER = LoggerFactory.getLogger(GameHold.class);
    private static final int BEFORE_FRAME_SECONDS = 5;

    private static final Duration NEVER_REACHED = Duration.ofSeconds(60);
    private static final Duration LIMIT = Duration.ofSeconds(60);

    private static final int WORKER_FRAMES = 3;
    private static final Duration REACH = Duration.ofSeconds(10);

    private static final Duration WRITES_WAIT = Duration.ofSeconds(30);
    private static final ThreadLocal<Boolean> HOLDING = ThreadLocal.withInitial(() -> false);

    private static volatile String holder = "";

    private static volatile long pausedSince;

    private static final AtomicLong MODS_OWN_NANOS = new AtomicLong();

    private static final Duration BUDGET = Duration.ofMillis(Flags.HOLD_BUDGET_MILLIS);

    private final List<CountDownLatch> released = new ArrayList<>();
    private @Nullable CountDownLatch game;
    private @Nullable CountDownLatch server;
    private final boolean owner;

    private volatile @Nullable Runnable reading;

    private final AtomicBoolean turn = new AtomicBoolean();

    private final boolean refuses;

    private boolean allPaused = true;

    private boolean hotwireWorkBefore;
    private volatile boolean screenAfterStart;

    private volatile boolean gameAlone;

    private GameHold(boolean owner, boolean refuses) {
        this.owner = owner;
        this.refuses = refuses;
    }

    private static volatile boolean isServerPaused;

    private static volatile Object lastCrash = new Object();
    private static volatile boolean gamePaused;

    private static volatile boolean stoppedByStart;

    private static final Semaphore TURN = new Semaphore(1);

    private static final BlockingQueue<Runnable> PAUSED_WORK = new LinkedBlockingQueue<>();
    private static final BlockingQueue<Runnable> PAUSED_GAME_WORK = new LinkedBlockingQueue<>();

    private static final Duration EDGE = Duration.ofMillis(250);

    public static void releaseForCrash() {
        lastCrash = new Object();
        PAUSED_WORK.add(GameHold::unblock);
        PAUSED_GAME_WORK.add(GameHold::unblock);
    }

    private static volatile long haltedAt;

    public static void onServerHalting() {
        haltedAt = System.nanoTime();
    }

    static boolean isServerPaused() {
        return isServerPaused;
    }

    static @Nullable CompletableFuture<Void> runOnPausedServer(Runnable work) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Runnable task = complete(work, done);
        PAUSED_WORK.add(task);
        if (!isServerPaused && PAUSED_WORK.remove(task)) {
            return null;
        }
        return done;
    }

    static @Nullable CompletableFuture<Void> runModsOwnOnPausedServer(Runnable work) {
        return runOnPausedServer(() -> {
            long began = System.nanoTime();
            try {
                work.run();
            } finally {
                MODS_OWN_NANOS.addAndGet(System.nanoTime() - began);
            }
        });
    }

    private static Runnable complete(Runnable work, CompletableFuture<Void> done) {
        return () -> {
            try {
                work.run();
                done.complete(null);
            } catch (RuntimeException | LinkageError e) {
                done.completeExceptionally(e);
            }
        };
    }

    public static CompletableFuture<Void> onGameBeforeNextFrame(Runnable work, Minecraft client) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                work.run();
                done.complete(null);
            } catch (RuntimeException | LinkageError e) {
                done.completeExceptionally(e);
            }
        };
        if (client.isSameThread()) {
            task.run();
        } else if (gamePaused) {
            PAUSED_GAME_WORK.add(task);

            if (!gamePaused && PAUSED_GAME_WORK.remove(task)) {
                client.execute(task);
            }
        } else {
            AtomicBoolean once = new AtomicBoolean();
            Runnable either = () -> {
                if (once.compareAndSet(false, true)) {
                    task.run();
                }
            };
            client.execute(either);
            GameParts.getHoldWork().runNextAtFrameEdge(either);
        }
        return done;
    }

    public static void await(Future<?> done, long seconds, String thread, String what)
            throws InterruptedException, ExecutionException, TimeoutException {
        try {
            done.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException slow) {
            LOGGER.info("[Hotwire] {} waits on the {}, which is at {}", what, thread,
                    new Telemetry.Plain(getPlaceOf(thread)));
            done.get(Math.max(1, seconds - 1), TimeUnit.SECONDS);
        }
    }

    private static @Nullable ThreadFrames findFramesOf(String thread) {
        return ThreadFrames.findWaitChain(thread);
    }

    private static @Nullable ThreadFrames findHoldFrames(String holding) {
        List<StackTraceElement[]> stacks = new ArrayList<>();
        List.of(holding, "Render thread", "Server thread").stream().distinct().forEach(name -> {
            Thread found = ThreadFrames.findThread(name);
            if (found != null && !found.equals(Thread.currentThread())) {
                stacks.add(found.getStackTrace());
            }
        });

        if (!stacks.isEmpty() && Arrays.stream(stacks.getFirst())
                .anyMatch(frame -> frame.getClassName().equals(ForkJoinTask.class.getName()))) {
            ThreadFrames.listThreads().stream()
                    .filter(worker -> worker instanceof ForkJoinWorkerThread
                            && (worker.getState() == Thread.State.RUNNABLE
                            || worker.getState() == Thread.State.BLOCKED))
                    .sorted(Comparator.comparing(worker -> !worker.getName().startsWith("hotwire-look-")))
                    .limit(WORKER_FRAMES).forEach(worker -> stacks.add(worker.getStackTrace()));
        }
        return ThreadFrames.chain(stacks);
    }

    static boolean isHotwireIn(Throwable frames) {
        for (Throwable at = frames; at != null; at = at.getCause()) {
            for (StackTraceElement frame : at.getStackTrace()) {
                if (frame.getClassName().startsWith("dev.moon.hotwire.")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String findFirstOwn(Throwable frames) {
        for (StackTraceElement frame : frames.getStackTrace()) {
            String type = frame.getClassName();
            if (!type.startsWith("java.") && !type.startsWith("jdk.") && !type.startsWith("sun.")) {
                return type + "." + frame.getMethodName();
            }
        }
        return "the JDK";
    }

    private static Object getStackOf(String thread) {
        Thread found = ThreadFrames.findThread(thread);
        return found == null ? "no such thread: it has ended" : Arrays.stream(found.getStackTrace()).limit(40)
                .map(StackTraceElement::toString).toList();
    }

    private static String getPlaceOf(String thread) {
        Thread found = ThreadFrames.findThread(thread);
        return found == null ? "no such thread: it has ended" : Arrays.stream(found.getStackTrace())
                .dropWhile(frame -> frame.getClassName().startsWith("java.")
                        || frame.getClassName().startsWith("jdk."))
                .limit(6).map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":"
                        + frame.getLineNumber()).collect(Collectors.joining(" "));
    }

    public static void run(RegistrationJournal.Where where, int count, Runnable work) {
        switch (where) {
            case GAME_BEFORE_FRAME -> onGameBeforeFrameAndWait(work, count + " entries put back");
            case GAME -> onGameAndWait(work);
            case SERVER -> {
                MinecraftServer server = GameClasses.findServer(Minecraft.getInstance());
                if (server != null) {
                    onServerAndWait(server, work);
                }
            }
            default -> work.run();
        }
    }

    public static boolean onGameBeforeFrameAndWait(Runnable work, String what) {
        CompletableFuture<Void> done = onGameBeforeNextFrame(work, Minecraft.getInstance());
        try {
            await(done, BEFORE_FRAME_SECONDS, "Render thread", what);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.warn("[Hotwire] {} could not be done on the game thread", what, e);
        } catch (TimeoutException e) {
            LOGGER.info("[Hotwire] {} runs once the game thread gets to it; the wait of {} s for it ran out", what,
                    BEFORE_FRAME_SECONDS);
            done.orTimeout(NEVER_REACHED.toSeconds(), TimeUnit.SECONDS).exceptionally(late -> {
                if (late instanceof TimeoutException never) {
                    tellUnreached(what, never);
                }
                return null;
            });
            return false;
        }
        return true;
    }

    private static void tellUnreached(String what, TimeoutException never) {
        ThreadFrames at = findFramesOf("Render thread");
        if (at != null && never.getCause() == null) {
            never.initCause(at);
        }
        if (at != null && !isHotwireIn(at)) {
            LOGGER.info("[Hotwire] {} was not reached by the game thread in {} s; it stands in no code of Hotwire's, at"
                    + " {}", what, NEVER_REACHED.toSeconds(), findFirstOwn(at));
        } else {
            LOGGER.warn("[Hotwire] {} could not be done on the game thread", what, never);
        }
    }

    public static void onGameAndWait(Runnable work) {
        try {
            await(onGameBeforeNextFrame(work, Minecraft.getInstance()), NEVER_REACHED.toSeconds(), "Render thread",
                    "work of a switch");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.error("[Hotwire] work on the game thread did not finish", e);
        } catch (TimeoutException e) {
            tellUnreached("work of a switch", e);
        }
    }

    static void onServerAndWait(MinecraftServer server, Runnable work) {
        CompletableFuture<Void> done = isServerPaused ? runOnPausedServer(work) : null;
        if (done == null) {
            if (server.isSameThread()) {
                work.run();
                return;
            }
            if (server.isStopped() || !server.getRunningThread().isAlive()) {
                LOGGER.info("[Hotwire] the server has stopped; work meant for its thread is skipped");
                return;
            }
            done = onServer(server, work);
        }
        try {
            await(done, 60, "Server thread", "work of a switch");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.error("[Hotwire] work on the server thread did not finish", e);
        }
    }

    static CompletableFuture<Void> onServer(MinecraftServer server, Runnable work) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        schedule(server, complete(work, done));
        return done;
    }

    private static void schedule(MinecraftServer server, Runnable work) {
        TickTask task = new TickTask(server.getTickCount() - 4, work);
        Spellings.runOnServerSoon(server, task);
    }

    private static void runPausedWork() {
        for (Runnable work = PAUSED_WORK.poll(); work != null; work = PAUSED_WORK.poll()) {
            work.run();
        }
    }

    public static void runUnheld(Runnable work) {
        if (HOLDING.get()) {
            work.run();
            return;
        }
        HOLDING.set(true);
        boolean before = Tripwire.markHotwireWork(true);
        try {
            work.run();
        } finally {
            HOLDING.set(false);
            Tripwire.markHotwireWork(before);
        }
    }

    public static boolean isGamePaused() {
        return gamePaused;
    }

    public static boolean isHeldByStart() {
        return stoppedByStart;
    }

    public static boolean isOverBudget() {
        long since = pausedSince;
        return HOLDING.get() && !UNBUDGETED.get() && since != 0
                && System.nanoTime() - since - MODS_OWN_NANOS.get() > BUDGET.toNanos();
    }

    private static final ThreadLocal<Boolean> UNBUDGETED = ThreadLocal.withInitial(() -> false);

    public static <T> T runUnbudgeted(Supplier<T> work) {
        boolean before = UNBUDGETED.get();
        UNBUDGETED.set(true);
        try {
            return work.get();
        } finally {
            UNBUDGETED.set(before);
        }
    }

    public static boolean isUnbudgeted() {
        return UNBUDGETED.get();
    }

    public static GameHold begin(Minecraft client) {
        return begin(client, false);
    }

    public static @Nullable GameHold beginOrRefuse(Minecraft client) {
        GameHold hold = begin(client, !UNBUDGETED.get());
        return hold.isRefused() ? null : hold;
    }

    private static GameHold begin(Minecraft client, boolean refuses) {
        if (HOLDING.get()) {
            return new GameHold(false, refuses);
        }
        HOLDING.set(true);
        GameHold hold = new GameHold(true, refuses);
        hold.takeTurn(client);
        hold.awaitEdgeWork(client);
        holder = Thread.currentThread().getName();
        hold.hotwireWorkBefore = Tripwire.markHotwireWork(true);

        boolean begun = false;
        try {
            LiveConnections.noteBeforeHold();
            hold.pauseThreads(client);
            if (hold.isRefused()) {
                return hold;
            }
            LiveConnections.drain();
            hold.reading = LiveConnections.stopReading();
            MODS_OWN_NANOS.set(0);
            pausedSince = System.nanoTime();
            GameParts.getHoldWork().runNextHoldWork();
            begun = true;
        } finally {
            if (!begun) {
                hold.release();
            }
        }
        return hold;
    }

    private void takeTurn(Minecraft client) {
        MinecraftServer server = GameClasses.findServer(client);
        if (client.isSameThread() || (server != null && server.isSameThread())) {
            return;
        }
        String other = holder;
        try {
            if (TURN.tryAcquire(REACH.toMillis(), TimeUnit.MILLISECONDS)) {
                this.turn.set(true);
            } else {
                Thread holding = ThreadFrames.findThread(other);
                List<StackTraceElement[]> stacks = new ArrayList<>();
                stacks.add(Thread.currentThread().getStackTrace());
                if (holding != null) {
                    stacks.add(holding.getStackTrace());
                }
                LOGGER.warn("[Hotwire] {}'s hold still ran after {} s; this one goes on beside it", other,
                        REACH.toSeconds(), ThreadFrames.chain(stacks));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitEdgeWork(Minecraft client) {
        MinecraftServer server = GameClasses.findServer(client);

        if (client.isSameThread() || (server != null && server.isSameThread()) || !this.turn.get()) {
            return;
        }
        long began = System.nanoTime();
        if (GameParts.getHoldWork().awaitEdgeWork(LIMIT.toMillis())) {
            LOGGER.info("[Hotwire] the hold waited {} ms for the game thread's work between two frames to end",
                    (System.nanoTime() - began) / 1_000_000);
        }
    }

    private void pauseThreads(Minecraft client) {
        MinecraftServer server = GameClasses.findServer(client);
        if (server != null && !server.isSameThread() && !server.isStopped()) {
            CountDownLatch paused = new CountDownLatch(1);
            CountDownLatch latch = this.pause();
            AtomicBoolean decided = new AtomicBoolean();
            long since = System.nanoTime();
            this.server = latch;
            Runnable pausing = () -> {
                if (!decided.compareAndSet(false, true)) {
                    return;
                }
                isServerPaused = true;
                try {
                    await(paused, latch, PAUSED_WORK, "server",
                            () -> (haltedAt != 0 && haltedAt - since >= 0) || !server.isRunning());
                } finally {
                    isServerPaused = false;
                    runPausedWork();
                }
            };
            schedule(server, pausing);

            for (long waited = 0; waited < REACH.toMillis() && !awaitEdge(paused); waited += EDGE.toMillis()) {
                if (ChunkWaits.isIn(server)) {
                    ChunkWaits.run(server, pausing);
                    break;
                }
            }

            if (this.onReached(paused, decided, "server")) {
                int writing = Spellings.countWritingChunks(server);
                if (!ChunkWaits.awaitWrites(() -> Spellings.countWritingChunks(server), REACH, WRITES_WAIT)) {
                    this.allPaused = false;
                    LOGGER.warn("[Hotwire] chunk saves were still being written after {} s with none done, or {} s in"
                            + " all, {} as the wait began and {} now; {}", REACH.toSeconds(), WRITES_WAIT.toSeconds(),
                            writing, Spellings.countWritingChunks(server),
                            this.refuses ? "the change is refused" : "the change goes on");
                }
            }
        }
        if (!this.isRefused()) {
            this.pauseGame(client);
        }
    }

    private boolean isRefused() {
        return this.refuses && !this.allPaused;
    }

    public boolean pauseGame(Minecraft client) {
        this.endServingGame();

        if (!client.isSameThread() && !stoppedByStart) {
            CountDownLatch paused = new CountDownLatch(1);
            CountDownLatch latch = this.pause();
            AtomicBoolean decided = new AtomicBoolean();
            this.game = latch;
            Runnable[] park = new Runnable[1];
            park[0] = () -> {
                if (GameParts.getHoldWork().isInsideEdgeWork()) {
                    LOGGER.info("[Hotwire] the game thread met the hold's park inside other work of its edge; it"
                            + " parks once that work ends");
                    GameParts.getHoldWork().runAtOuterEdge(park[0]);
                    return;
                }
                if (decided.compareAndSet(false, true)) {
                    gamePaused = true;
                    try {
                        await(paused, latch, PAUSED_GAME_WORK, "game", () -> false);
                    } finally {
                        gamePaused = false;
                        runPausedGameWork();
                    }
                }

                if (!this.screenAfterStart) {
                    ModViews.rebuild();
                }
            };
            GameParts.getHoldWork().runNextAtFrameEdge(park[0]);

            CountDownLatch served = new CountDownLatch(0);
            if (!awaitEdge(paused)) {
                client.execute(GameParts.getHoldWork()::runAtFrameEdge);
                served = this.serveChunks(client, decided);
            }
            boolean reached = this.onReached(paused, decided, "game");
            awaitServed(served);
            return reached;
        }
        return true;
    }

    private CountDownLatch serveChunks(Minecraft client, AtomicBoolean decided) {
        CountDownLatch served = new CountDownLatch(1);
        MinecraftServer server = GameClasses.findServer(client);
        Thread game = ThreadFrames.findThread("Render thread");
        if (this.server == null || server == null || !isServerPaused || game == null
                || !isInChunkWait(game.getStackTrace())) {
            served.countDown();
            return served;
        }
        PAUSED_WORK.add(() -> {
            try {
                while (!decided.get()) {
                    runChunkTasks(server);
                }
            } finally {
                served.countDown();
            }
        });
        return served;
    }

    private static void runChunkTasks(MinecraftServer server) {
        boolean ran = false;
        for (ServerLevel level : server.getAllLevels()) {
            ran |= level.getChunkSource().pollTask();
        }
        if (!ran) {
            LockSupport.parkNanos(1_000_000L);
        }
    }

    private void serveGame(MinecraftServer server, Thread game) {
        if (!this.gameAlone || !isServerPaused) {
            return;
        }
        if (game.getState() == Thread.State.WAITING && isInChunkWait(game.getStackTrace())) {
            runChunkTasks(server);
        } else {
            LockSupport.parkNanos(5_000_000L);
        }
        PAUSED_WORK.add(() -> this.serveGame(server, game));
    }

    private void endServingGame() {
        if (!this.gameAlone) {
            return;
        }
        this.gameAlone = false;
        CountDownLatch served = new CountDownLatch(1);
        if (runOnPausedServer(served::countDown) != null) {
            awaitServed(served);
        }
    }

    private static boolean isInChunkWait(StackTraceElement[] stack) {
        for (StackTraceElement frame : stack) {
            if (frame.getClassName().equals(ServerChunkCache.class.getName())) {
                return true;
            }
        }
        return false;
    }

    private static void awaitServed(CountDownLatch served) {
        try {
            if (!served.await(REACH.toSeconds(), TimeUnit.SECONDS)) {
                LOGGER.warn("[Hotwire] the server still ran its chunk tasks for the game thread after {} s",
                        REACH.toSeconds());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void buildScreenAfterStart() {
        this.screenAfterStart = true;
    }

    public void releaseGame() {
        if (this.game != null) {
            this.game.countDown();
            PAUSED_GAME_WORK.add(GameHold::unblock);

            pausedSince = 0;
            MinecraftServer parked = GameClasses.findServer(Minecraft.getInstance());
            Thread drawing = ThreadFrames.findThread("Render thread");
            if (isServerPaused && parked != null && drawing != null) {
                this.gameAlone = true;
                PAUSED_WORK.add(() -> this.serveGame(parked, drawing));
            }
        }
    }

    public void release() {
        this.gameAlone = false;
        for (CountDownLatch latch : this.released) {
            latch.countDown();
        }
        if (this.server != null) {
            PAUSED_WORK.add(GameHold::unblock);
        }
        if (this.game != null) {
            PAUSED_GAME_WORK.add(GameHold::unblock);
        }
        if (this.owner) {
            Runnable read = this.reading;
            this.reading = null;
            if (read != null) {
                read.run();
            }
            LiveConnections.forgetAfterHold();
            HOLDING.set(false);
            pausedSince = 0;
            Tripwire.markHotwireWork(this.hotwireWorkBefore);
            if (this.turn.compareAndSet(true, false)) {
                TURN.release();
            }
        }
    }

    private static boolean awaitEdge(CountDownLatch paused) {
        try {
            return paused.await(EDGE.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private CountDownLatch pause() {
        CountDownLatch latch = new CountDownLatch(1);
        this.released.add(latch);
        return latch;
    }

    private boolean onReached(CountDownLatch paused, AtomicBoolean decided, String thread) {
        try {
            if (!paused.await(REACH.toSeconds(), TimeUnit.SECONDS) && decided.compareAndSet(false, true)) {
                this.allPaused = false;
                String name = thread.equals("server") ? "Server thread" : "Render thread";

                String what = this.refuses ? "the change is refused" : "the change goes on unheld";
                if (CrashReports.isGoingDown()) {
                    LOGGER.info("[Hotwire] the {} thread did not park in {} s as the game goes down on a crash; {}",
                            thread, REACH.toSeconds(), what);
                } else if (CloseGuard.isBegun()) {
                    LOGGER.info("[Hotwire] the {} thread did not park in {} s as the game closes; {}", thread,
                            REACH.toSeconds(), what);
                } else {
                    Thread found = ThreadFrames.findThread(name);
                    StackTraceElement[] first = found == null ? new StackTraceElement[0] : found.getStackTrace();
                    pauseQuietly(EDGE);
                    boolean same = found != null && Arrays.equals(first, found.getStackTrace());
                    boolean running = found != null && found.getState() == Thread.State.RUNNABLE;
                    LOGGER.info("[Hotwire] the {} thread a moment later: {}", thread, new Telemetry.Plain(
                            "the same frames " + same + ", running " + running));
                    List<StackTraceElement[]> stacks = new ArrayList<>(ThreadFrames.findWaitStacks(name));
                    ThreadFrames frames = ThreadFrames.chain(stacks);

                    if (!same && running && frames != null && !isHotwireIn(frames)) {
                        LOGGER.info("[Hotwire] the {} thread did not park in {} s, at work in a mod's own code; {};"
                                + " it is at {}", thread, REACH.toSeconds(), what, getStackOf(name));
                    } else {
                        stacks.add(Thread.currentThread().getStackTrace());
                        LOGGER.warn("[Hotwire] the {} thread did not park in {} s; {}; it is at {}", thread,
                                REACH.toSeconds(), what, getStackOf(name), ThreadFrames.chain(stacks));
                    }
                }
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return true;
    }

    private static void pauseQuietly(Duration time) {
        try {
            Thread.sleep(time.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void unblock() {
    }

    public static void holdGameUntil(CountDownLatch release) {
        gamePaused = true;
        stoppedByStart = true;
        try {
            await(new CountDownLatch(1), release, PAUSED_GAME_WORK, "game", () -> false);
        } finally {
            stoppedByStart = false;
            gamePaused = false;
            runPausedGameWork();
        }
        ModViews.rebuild();
    }

    private static void runPausedGameWork() {
        for (Runnable work = PAUSED_GAME_WORK.poll(); work != null; work = PAUSED_GAME_WORK.poll()) {
            work.run();
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static void await(CountDownLatch paused, CountDownLatch latch, BlockingQueue<Runnable> work,
            String thread, BooleanSupplier stopping) {
        Object crash = lastCrash;
        paused.countDown();
        long said = System.nanoTime();

        boolean drawing = thread.equals("game");
        if (drawing) {
            HoldFrame.begin();
        }
        try {
            while (latch.getCount() > 0 && lastCrash == crash && !stopping.getAsBoolean()) {
                Runnable next = work.poll(drawing ? 15 : 1000, TimeUnit.MILLISECONDS);
                if (next != null) {
                    next.run();
                    if (drawing) {
                        HoldFrame.freeIfDue();
                    }
                }
                if (drawing) {
                    HoldFrame.drawIfDue();
                }
                if (System.nanoTime() - said > LIMIT.toNanos()) {
                    said = System.nanoTime();
                    String holding = holder;
                    LOGGER.warn("[Hotwire] the {} thread has been held for over {} s; the hold's own thread, {}, is"
                            + " at {}", thread, LIMIT.toSeconds(), holding, getStackOf(holding),
                            findHoldFrames(holding));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
