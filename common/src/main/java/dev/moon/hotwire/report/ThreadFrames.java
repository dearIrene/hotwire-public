package dev.moon.hotwire.report;

import dev.moon.hotwire.telemetry.Telemetry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

public final class ThreadFrames extends Throwable implements Telemetry.Grouped {
    private static final long serialVersionUID = 1L;

    private static final Pattern PREFIX = Pattern.compile("^.*/(?!0x)");
    private final String group;

    ThreadFrames(StackTraceElement[] frames, @Nullable ThreadFrames waitedOn) {
        super(null, waitedOn, false, true);
        this.setStackTrace(frames);
        this.group = FreezeBlame.findWhere(frames);
    }

    public static ThreadFrames fromLines(List<String> lines) {
        StackTraceElement[] frames = lines.stream().map(line -> {
            int open = line.indexOf('(');
            String bare = PREFIX.matcher(open < 0 ? line : line.substring(0, open)).replaceFirst("");
            int dot = bare.lastIndexOf('.');
            return dot <= 0 ? null : new StackTraceElement(bare.substring(0, dot), bare.substring(dot + 1), null, -1);
        }).filter(frame -> frame != null).toArray(StackTraceElement[]::new);
        return new ThreadFrames(frames, null);
    }

    public static @Nullable ThreadFrames findGameAndWorkers() {
        List<StackTraceElement[]> stacks = new ArrayList<>();
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (thread.getName().equals("Render thread")) {
                stacks.addFirst(stack);
            } else if (thread.getName().startsWith("Worker-") && Arrays.stream(stack)
                    .anyMatch(frame -> !frame.getClassName().startsWith("java.")
                            && !frame.getClassName().startsWith("jdk."))) {
                stacks.add(stack);
            }
        });
        return chain(stacks);
    }

    public static @Nullable ThreadFrames findSwitchStanding() {
        List<StackTraceElement[]> stacks = new ArrayList<>();
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (thread.getName().equals("Render thread")) {
                stacks.addFirst(stack);
            } else if (thread.getName().equals("Server thread") || (thread.getName().startsWith("hotwire-")
                    && Arrays.stream(stack).anyMatch(frame -> frame.getClassName().endsWith(".SwitchRunner")))) {
                stacks.add(stack);
            }
        });
        return chain(stacks);
    }

    public static @Nullable ThreadFrames chain(List<StackTraceElement[]> stacks) {
        ThreadFrames chain = null;
        for (int at = stacks.size() - 1; at >= 0; at--) {
            chain = new ThreadFrames(stacks.get(at), chain);
        }
        return chain;
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }

    @Override
    public String getGroup() {
        return this.group;
    }
}
