package dev.moon.hotwire.redefine;

import dev.moon.hotwire.jvm.JvmAccess;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class MissedRuns {
    private static final Logger LOGGER = LoggerFactory.getLogger(MissedRuns.class);

    private record Reach(Class<?> task, VarHandle time, VarHandle period, StackWalker frames, Method values) {
    }

    private static volatile @Nullable Reach reach;

    private static volatile boolean missing;

    private MissedRuns() {
    }

    static void skip(String mod, long waitedNanos) {
        Reach found = waitedNanos > 0 ? findReach() : null;
        if (found == null) {
            return;
        }
        try {
            List<StackWalker.StackFrame> marks = found.frames().walk(frames -> frames
                    .filter(frame -> (frame.getDeclaringClass() == found.task() && frame.getMethodName().equals("run"))
                            || (frame.getDeclaringClass() == ThreadPoolExecutor.class
                            && frame.getMethodName().equals("runWorker")))
                    .toList());
            Object task = null;
            for (StackWalker.StackFrame mark : marks) {
                Object receiver = findThis(found, mark);
                if (mark.getDeclaringClass() == found.task() && found.task().isInstance(receiver)) {
                    task = receiver;
                } else if (receiver instanceof ScheduledThreadPoolExecutor pool) {
                    runLateOnce(found, pool, mod);
                }
            }

            if (task != null && (long) found.period().get(task) > 0) {
                found.time().getAndAdd(task, waitedNanos);
                LOGGER.debug("[Hotwire] {}'s task on a fixed rate moved on by the {} ms it waited",
                        Thread.currentThread().getName(), waitedNanos / 1_000_000);
            }
        } catch (RuntimeException | LinkageError e) {
        }
    }

    private static void runLateOnce(Reach found, ScheduledThreadPoolExecutor pool, String mod) {
        if (!mod.equals(TripwireSites.findModOfClass(pool.getClass().getName().replace('.', '/')))) {
            return;
        }
        BlockingQueue<Runnable> queue = pool.getQueue();
        long now = System.nanoTime();
        int moved = 0;
        for (Runnable queued : queue.toArray(new Runnable[0])) {
            if (!found.task().isInstance(queued)) {
                continue;
            }
            long period = (long) found.period().get(queued);
            if (period > 0 && now - (long) found.time().get(queued) >= period && queue.remove(queued)) {
                found.time().set(queued, now);
                queue.add(queued);
                moved++;
            }
        }
        if (moved > 0) {
            LOGGER.debug("[Hotwire] {} of {}'s tasks on a fixed rate, a period or more late, run once now", moved, mod);
        }
    }

    private static @Nullable Object findThis(Reach found, StackWalker.StackFrame frame) {
        try {
            Object[] values = (Object[]) found.values().invoke(frame);
            return values.length > 0 ? values[0] : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static @Nullable Reach findReach() {
        Reach known = reach;
        if (known != null || missing) {
            return known;
        }
        Instrumentation open = JvmAccess.findCurrent();
        if (open == null) {
            return null;
        }
        try {
            Set<Module> self = Set.of(MissedRuns.class.getModule());
            open.redefineModule(Object.class.getModule(), Set.of(), Map.of(),
                    Map.of("java.lang", self, "java.util.concurrent", self), Set.of(), Map.of());
            Class<?> task = Class.forName("java.util.concurrent.ScheduledThreadPoolExecutor$ScheduledFutureTask");
            MethodHandles.Lookup in = MethodHandles.privateLookupIn(task, MethodHandles.lookup());
            Class<?> live = Class.forName("java.lang.LiveStackFrame");
            Method walker = live.getDeclaredMethod("getStackWalker", Set.class);
            walker.setAccessible(true);
            Method values = live.getDeclaredMethod("getLocals");
            values.setAccessible(true);
            Reach made = new Reach(task, in.findVarHandle(task, "time", long.class),
                    in.findVarHandle(task, "period", long.class),
                    (StackWalker) walker.invoke(null, EnumSet.of(StackWalker.Option.RETAIN_CLASS_REFERENCE)), values);
            reach = made;
            return made;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            missing = true;
            LOGGER.debug("[Hotwire] a waiting task on a fixed rate runs the periods it missed: no way in ({})",
                    e.toString());
            return null;
        }
    }
}
