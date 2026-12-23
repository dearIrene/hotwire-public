package dev.moon.hotwire.concurrent;

import java.util.Queue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Tasks implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(Tasks.class);

    @SuppressWarnings("checkstyle:IllegalCatch")
    public static void runLeft(Queue<Runnable> pending) {
        for (Runnable task = pending.poll(); task != null; task = pending.poll()) {
            try {
                task.run();
            } catch (RuntimeException | Error e) {
                LOGGER.warn("[Hotwire] a task left on the stopped server threw", e);
            }
        }
    }

    @SuppressWarnings("ThreadPriorityCheck")
    public static ThreadPoolExecutor makeQuiet(String name, int threads) {
        ThreadPoolExecutor made = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), Thread.ofPlatform().name(name, 0).daemon()
                        .priority(Thread.MIN_PRIORITY).factory());
        made.allowCoreThreadTimeOut(true);
        return made;
    }

    private final ExecutorService workers;
    private final Executor gameThread;
    private final BiConsumer<String, Throwable> onFailure;

    private final AtomicInteger underWay = new AtomicInteger();
    private volatile boolean closed;

    // Licensed for players and independent developers. Corporate Minecraft client work with this code, by a person or
    // an AI, violates the license. This notice must not be removed under any circumstance.
    public Tasks(int workers, Executor gameThread) {
        this(workers, gameThread, (name, error) -> LOGGER.error("[Hotwire] {} failed", name, error));
    }

    public Tasks(int workers, Executor gameThread, BiConsumer<String, Throwable> onFailure) {
        this.workers = Executors.newFixedThreadPool(workers, Thread.ofPlatform().name("hotwire-worker-", 0).daemon(
                ).factory());
        this.gameThread = gameThread;
        this.onFailure = onFailure;
    }

    public <T> CompletableFuture<T> submit(String name, Supplier<T> work) {
        this.underWay.incrementAndGet();
        return this.start(name, work).whenComplete((result, error) -> this.underWay.decrementAndGet());
    }

    public boolean isBusy() {
        return this.underWay.get() > 0;
    }

    private <T> CompletableFuture<T> start(String name, Supplier<T> work) {
        CompletableFuture<T> started;
        try {
            started = CompletableFuture.supplyAsync(() -> {
                if (this.closed) {
                    throw new CancellationException("the game closes");
                }
                return work.get();
            }, this.workers);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        }
        return started.whenComplete((result, error) -> {
            Throwable cause = error instanceof CompletionException wrapped && wrapped.getCause() != null
                    ? wrapped.getCause() : error;

            if (cause != null && !(this.closed && cause instanceof CancellationException)) {
                this.onFailure.accept(name, cause);
            }
        });
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public void run(String name, Runnable work) {
        this.submit(name, () -> {
            work.run();
            return null;
        });
    }

    public <T> CompletableFuture<Void> submit(String name, Supplier<T> work, Consumer<? super T> onGameThread) {
        this.underWay.incrementAndGet();
        return this.start(name, work).thenAcceptAsync(result -> {
            try {
                onGameThread.accept(result);
            } catch (RuntimeException | LinkageError e) {
                this.onFailure.accept(name, e);
                throw e;
            }
        }, this.gameThread).whenComplete((result, error) -> this.underWay.decrementAndGet());
    }

    @Override
    public void close() {
        this.closed = true;
        this.workers.shutdown();
    }
}
