package dev.moon.hotwire.jvm;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

public final class ThreadCost {
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private final long began = System.nanoTime();
    private final long ran = THREADS.getCurrentThreadCpuTime();
    private final long made = findMade();

    private static long findMade() {
        return THREADS instanceof com.sun.management.ThreadMXBean counts ? counts.getCurrentThreadAllocatedBytes() : 0;
    }

    @Override
    public String toString() {
        return (System.nanoTime() - this.began) / 1_000_000 + " ms, "
                + (THREADS.getCurrentThreadCpuTime() - this.ran) / 1_000_000 + " ms of it running, "
                + (findMade() - this.made) / (1 << 20) + " MB made";
    }
}
