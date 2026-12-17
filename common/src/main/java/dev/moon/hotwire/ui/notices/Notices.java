package dev.moon.hotwire.ui.notices;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

public final class Notices {
    private static final int MOST = 3;
    private static volatile List<Notice> showing = List.of();

    private static final Map<String, Float> resting = new HashMap<>();
    private static final Set<String> seen = new HashSet<>();

    private static volatile @Nullable Consumer<Notice> whenShown;

    private static final int MOST_TOLD = 400;
    private static final List<Told> told = new ArrayList<>();

    public record Told(long atMillis, Notice notice) {
    }

    private Notices() {
    }

    public static void show(String title, String line) {
        show(title.equals("Hotwire") ? ofLine(line) : Notice.ofBad(title, line));
    }

    static Notice ofLine(String line) {
        int end = findSentenceEnd(line);
        return end < 0 ? Notice.ofDone(line, "")
                : Notice.ofDone(line.substring(0, end + 1).strip(), line.substring(end + 1).strip());
    }

    private static int findSentenceEnd(String line) {
        for (int i = 0; i < line.length() - 1; i++) {
            char c = line.charAt(i);

            if (((c == '.' || c == '!' || c == '?') && line.charAt(i + 1) == ' ') || c == '\u3002' || c == '\uff01') {
                return i;
            }
        }
        return -1;
    }

    public static synchronized void show(Notice notice) {
        if (notice.title().isBlank()) {
            return;
        }
        remember(notice);
        List<Notice> next = new ArrayList<>(showing);
        int at = indexOf(next, notice.key());
        if (at >= 0) {
            next.set(at, notice);
        } else {
            while (next.size() >= MOST) {
                forget(next.removeFirst().key());
            }
            next.add(notice);
            seen.remove(notice.key());
        }
        resting.put(notice.key(), notice.findRest());
        showing = List.copyOf(next);
        Consumer<Notice> told = whenShown;
        if (told != null) {
            told.accept(notice);
        }
    }

    public static synchronized boolean replace(Notice notice) {
        int at = indexOf(showing, notice.key());
        if (at < 0) {
            return false;
        }
        List<Notice> next = new ArrayList<>(showing);
        next.set(at, notice);
        resting.put(notice.key(), notice.findRest());
        showing = List.copyOf(next);
        Consumer<Notice> told = whenShown;
        if (told != null) {
            told.accept(notice);
        }
        return true;
    }

    public static void onShown(Consumer<Notice> listener) {
        whenShown = listener;
    }

    private static void remember(Notice notice) {
        if (notice.progress() >= 0) {
            return;
        }
        if (!told.isEmpty()) {
            Notice last = told.getLast().notice();
            if (last.key().equals(notice.key()) && last.title().equals(notice.title())
                    && last.detail().equals(notice.detail())) {
                return;
            }
        }
        told.add(new Told(System.currentTimeMillis(), notice));
        if (told.size() > MOST_TOLD) {
            told.removeFirst();
        }
    }

    public static synchronized List<Told> getTold() {
        return List.copyOf(told.reversed());
    }

    public static synchronized void drop(Notice notice) {
        int at = indexOf(showing, notice.key());
        if (at >= 0) {
            List<Notice> next = new ArrayList<>(showing);
            next.remove(at);
            showing = List.copyOf(next);
            forget(notice.key());
        }
    }

    private static void forget(String key) {
        resting.remove(key);
        seen.remove(key);
    }

    static synchronized float drain(String key, float dt) {
        float left = resting.getOrDefault(key, 0f) - dt;
        resting.put(key, left);
        return left;
    }

    static synchronized float findRestLeft(String key) {
        return resting.getOrDefault(key, 0f);
    }

    static synchronized boolean markSeen(String key) {
        return seen.add(key);
    }

    public static synchronized void clear() {
        showing = List.of();
        resting.clear();
        seen.clear();
        told.clear();
    }

    public static List<Notice> getShowing() {
        return showing;
    }

    static int indexOf(List<Notice> notices, String key) {
        for (int at = 0; at < notices.size(); at++) {
            if (notices.get(at).key().equals(key)) {
                return at;
            }
        }
        return -1;
    }
}
