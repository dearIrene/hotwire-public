package dev.moon.hotwire.redefine;

import dev.moon.hotwire.jvm.JvmAccess;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    static void skip(long waitedNanos) {
        Reach found = waitedNanos > 0 ? findReach() : null;
        if (found == null) {
            return;
        }
        try {
            Optional<StackWalker.StackFrame> run = found.frames().walk(frames -> frames
                    .filter(frame -> frame.getDeclaringClass() == found.task() && frame.getMethodName().equals("run"))
                    .findFirst());
            Object task = run.isPresent() ? findThis(found, run.get()) : null;

            if (task != null && (long) found.period().get(task) > 0) {
                found.time().getAndAdd(task, waitedNanos);
                LOGGER.debug("[Hotwire] {}'s task on a fixed rate moved on by the {} ms it waited",
                        Thread.currentThread().getName(), waitedNanos / 1_000_000);
            }
        } catch (RuntimeException | LinkageError e) {
        }
    }

    private static @Nullable Object findThis(Reach found, StackWalker.StackFrame frame) {
        try {
            Object[] values = (Object[]) found.values().invoke(frame);
            return values.length > 0 && found.task().isInstance(values[0]) ? values[0] : null;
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
