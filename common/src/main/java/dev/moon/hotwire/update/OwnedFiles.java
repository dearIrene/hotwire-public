package dev.moon.hotwire.update;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class OwnedFiles {
    private static final Map<String, Integer> OWNED = new ConcurrentHashMap<>();

    private OwnedFiles() {
    }

    public static Runnable begin(Set<String> ids) {
        Set<String> owned = Set.copyOf(ids);
        owned.forEach(id -> OWNED.merge(id, 1, Integer::sum));
        return () -> owned.forEach(id -> OWNED.computeIfPresent(id, (key, count) -> count > 1 ? count - 1 : null));
    }

    public static boolean isOwned(String id) {
        return OWNED.containsKey(id);
    }
}
