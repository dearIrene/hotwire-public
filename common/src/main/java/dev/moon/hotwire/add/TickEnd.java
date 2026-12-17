package dev.moon.hotwire.add;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.jspecify.annotations.Nullable;

public final class TickEnd {
    private static final Queue<Runnable> DUE = new ConcurrentLinkedQueue<>();

    private TickEnd() {
    }

    public static void run(Runnable work) {
        DUE.add(work);
    }

    public static void runDue() {
        for (int left = DUE.size(); left > 0; left--) {
            Runnable due = DUE.poll();
            if (due == null) {
                return;
            }
            due.run();
        }
    }
}
