package dev.moon.hotwire.concurrent;

import java.util.function.BooleanSupplier;

public final class Pace {
    private static final long WORK_NANOS = 10_000_000;
    private static final int REST = 9;
    private static final long SLICE_MILLIS = 10;

    private static final ThreadLocal<Long> RESTED = new ThreadLocal<>();
    private static volatile BooleanSupplier due = () -> false;

    private Pace() {
    }

    public static void watch(BooleanSupplier due) {
        Pace.due = due;
    }

    public static void run(Runnable work) {
        RESTED.set(System.nanoTime());
        try {
            work.run();
        } finally {
            RESTED.remove();
        }
    }

    public static boolean isDue() {
        return due.getAsBoolean();
    }

    public static void rest() {
        Long since = RESTED.get();
        if (since != null && rest(since, due)) {
            RESTED.set(System.nanoTime());
        }
    }

    public static boolean rest(long since, BooleanSupplier stays) {
        long began = System.nanoTime();
        long worked = began - since;
        if (worked < WORK_NANOS) {
            return false;
        }
        while (stays.getAsBoolean() && System.nanoTime() - began < worked * REST) {
            try {
                Thread.sleep(SLICE_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return true;
    }
}
