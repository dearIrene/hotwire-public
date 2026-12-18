package dev.moon.hotwire.report;

import dev.moon.hotwire.switching.SwitchTimes;
import dev.moon.hotwire.telemetry.Telemetry;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

public final class ThreadFrames extends Throwable implements Telemetry.Grouped {
    private static final long serialVersionUID = 1L;

    private static final Pattern PREFIX = Pattern.compile("^.*/(?!0x)");
    private final String group;

    ThreadFrames(StackTraceElement[] frames, @Nullable ThreadFrames waitedOn) {
        this(frames, waitedOn, null);
    }

    ThreadFrames(StackTraceElement[] frames, @Nullable ThreadFrames waitedOn, @Nullable String state) {
        super(state, waitedOn, false, true);
        this.setStackTrace(frames);
        this.group = FreezeBlame.findWhere(frames);
    }

    static String describeWait(ThreadInfo thread, long gameThread) {
        LockInfo lock = thread.getLockInfo();
        return thread.getThreadState() + (lock == null ? "" : " on " + lock.getClassName()
                + (thread.getLockOwnerId() == gameThread ? " held by the game's thread" : ""));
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

        Thread running = SwitchTimes.findRunning();
        Thread.getAllStackTraces().forEach((thread, stack) -> {
            if (thread.getName().equals("Render thread")) {
                stacks.addFirst(stack);
            } else if (thread.equals(running) || thread.getName().equals("Server thread")
                    || (thread.getName().startsWith("hotwire-")
                    && Arrays.stream(stack).anyMatch(frame -> frame.getClassName().endsWith(".SwitchRunner")))) {
                stacks.add(stack);
            }
        });
        return chain(stacks);
    }

    private static final int WAIT_DEPTH = 4;

    public static List<Thread> listThreads() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        Thread[] all;
        int count;
        do {
            all = new Thread[root.activeCount() + 16];
            count = root.enumerate(all, true);
        } while (count == all.length);
        return Arrays.asList(all).subList(0, count);
    }

    public static @Nullable Thread findThread(String name) {
        return listThreads().stream().filter(thread -> thread.getName().equals(name)).findFirst().orElse(null);
    }

    public static @Nullable ThreadFrames findWaitChain(String name) {
        return chain(findWaitStacks(name));
    }

    public static List<StackTraceElement[]> findWaitStacks(String name) {
        Map<Long, Thread> byId = new HashMap<>();
        Map<Integer, Thread> byIdentity = new HashMap<>();
        Thread at = null;
        for (Thread one : listThreads()) {
            byId.put(one.threadId(), one);
            byIdentity.put(System.identityHashCode(one), one);
            if (one.getName().equals(name)) {
                at = one;
            }
        }
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        List<StackTraceElement[]> stacks = new ArrayList<>();
        Set<Thread> seen = new HashSet<>();
        for (int depth = 0; at != null && depth < WAIT_DEPTH && seen.add(at); depth++) {
            ThreadInfo info = threads.getThreadInfo(at.threadId(), Integer.MAX_VALUE);
            if (info == null) {
                break;
            }
            stacks.add(info.getStackTrace());
            LockInfo lock = info.getLockInfo();
            if (info.getLockOwnerId() >= 0) {
                at = byId.get(info.getLockOwnerId());
            } else if (lock != null) {
                Thread joined = byIdentity.get(lock.getIdentityHashCode());
                at = joined != null && lock.getClassName().equals(joined.getClass().getName()) ? joined : null;
            } else {
                at = null;
            }
        }
        return stacks;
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
