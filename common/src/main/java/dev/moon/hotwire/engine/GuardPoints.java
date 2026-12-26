package dev.moon.hotwire.engine;

import dev.moon.hotwire.report.Causes;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

final class GuardPoints {
    private static final String CATCH = "hotwire$catch";
    private static final Set<Point> POINTS = ConcurrentHashMap.newKeySet();

    record Point(String owner, String method, int below) {
    }

    private GuardPoints() {
    }

    static void note() {
        Point point = findPoint(new Throwable().getStackTrace());
        if (point != null) {
            POINTS.add(point);
        }
    }

    static List<StackTraceElement> cut(Throwable thrown) {
        return cut(Causes.getFrames(thrown), POINTS);
    }

    static @Nullable Point findPoint(StackTraceElement[] now) {
        for (int at = 0; at + 1 < now.length; at++) {
            if (now[at].getMethodName().contains(CATCH) && !now[at + 1].getMethodName().contains(CATCH)) {
                return new Point(now[at + 1].getClassName(), now[at + 1].getMethodName(), now.length - (at + 1));
            }
        }
        return null;
    }

    static List<StackTraceElement> cut(StackTraceElement[] frames, Collection<Point> points) {
        for (int at = 0; at < frames.length; at++) {
            if (frames[at].getMethodName().contains(CATCH)) {
                return Arrays.asList(frames).subList(0, at);
            }
        }

        int cut = frames.length;
        for (Point point : points) {
            int at = frames.length - point.below();
            if (at >= 0 && at < cut && frames[at].getClassName().equals(point.owner())
                    && frames[at].getMethodName().equals(point.method())) {
                cut = at;
            }
        }
        return Arrays.asList(frames).subList(0, cut);
    }
}
