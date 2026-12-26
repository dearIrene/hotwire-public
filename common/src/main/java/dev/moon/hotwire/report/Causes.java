package dev.moon.hotwire.report;

import dev.moon.hotwire.classfile.GameNames;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Causes {
    private static final int DEEPEST = 32;

    private Causes() {
    }

    public static List<Throwable> list(Throwable thrown) {
        List<Throwable> chain = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable at = thrown; at != null && chain.size() < DEEPEST && seen.add(at); at = at.getCause()) {
            chain.add(at);
        }
        return chain;
    }

    public static StackTraceElement[] getFrames(Throwable thrown) {
        StackTraceElement[] frames = thrown.getStackTrace();
        if (!(thrown instanceof StackOverflowError)) {
            return frames;
        }
        List<String> names = Arrays.stream(frames).map(frame -> frame.getClassName() + "." + frame.getMethodName())
                .toList();
        Map<String, Integer> times = new HashMap<>();
        names.forEach(name -> times.merge(name, 1, Integer::sum));

        int often = Math.max(8, times.values().stream().mapToInt(Integer::intValue).max().orElse(0) / 4);

        int from = frames.length / 2;
        while (from > 0 && times.getOrDefault(names.get(from), 0) >= often
                && times.getOrDefault(names.get(from - 1), 0) >= often) {
            from--;
        }
        return from == frames.length / 2 ? frames : Arrays.copyOfRange(frames, from, frames.length);
    }

    public static Throwable findInnermost(Throwable thrown) {
        return list(thrown).getLast();
    }

    public static boolean hasCause(Throwable thrown, Class<? extends Throwable> type) {
        return list(thrown).stream().anyMatch(type::isInstance);
    }

    public static boolean isRefusedByGame(Throwable thrown) {
        Throwable innermost = findInnermost(thrown);
        return innermost instanceof IllegalArgumentException && innermost.getStackTrace().length > 0
                && Arrays.stream(innermost.getStackTrace())
                .takeWhile(frame -> !frame.getClassName().startsWith("java.util.concurrent."))
                .allMatch(frame -> (GameNames.isGame(frame.getClassName())
                        || frame.getClassName().startsWith("java.") || frame.getClassName().startsWith("jdk."))
                        && (!frame.getMethodName().contains("$") || frame.getMethodName().startsWith("lambda$")));
    }

    public static boolean isDeviceLost(Throwable thrown) {
        for (Throwable cause : list(thrown)) {
            String said = String.valueOf(cause.getMessage());
            if ("GpuDeviceLossException".equals(cause.getClass().getSimpleName())
                    || (cause instanceof IllegalStateException && (said.contains(VULKAN_WAIT)
                            || said.startsWith(OPENGL_WAIT)))) {
                return true;
            }
        }
        return false;
    }

    private static final String VULKAN_WAIT = "timeout reached when waiting for VK semaphore";
    private static final String OPENGL_WAIT = "Failed to complete GPU fence";

    public static void dropCatchFrames(Throwable thrown) {
        for (Throwable at : list(thrown)) {
            StackTraceElement[] frames = at.getStackTrace();
            List<StackTraceElement> kept = new ArrayList<>(frames.length);
            for (StackTraceElement frame : frames) {
                if (!frame.getMethodName().contains(CATCH)) {
                    kept.add(frame);
                }
            }
            if (kept.size() < frames.length) {
                at.setStackTrace(kept.toArray(StackTraceElement[]::new));
            }
        }
    }

    private static final String CATCH = "hotwire$catch";
}
