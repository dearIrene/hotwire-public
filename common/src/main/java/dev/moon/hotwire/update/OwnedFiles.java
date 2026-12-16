package dev.moon.hotwire.update;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class OwnedFiles {
    private static final Map<String, Integer> APPLYING = new ConcurrentHashMap<>();
    private static final Set<String> KEPT = ConcurrentHashMap.newKeySet();

    private OwnedFiles() {
    }

    public interface Applying {
        void end(boolean wentThrough);
    }

    public static Applying begin(Set<String> ids) {
        Set<String> owned = Set.copyOf(ids);
        owned.forEach(id -> APPLYING.merge(id, 1, Integer::sum));
        return wentThrough -> {
            if (wentThrough) {
                KEPT.addAll(owned);
            }
            owned.forEach(id -> APPLYING.computeIfPresent(id, (key, count) -> count > 1 ? count - 1 : null));
        };
    }

    public static boolean isOwned(String id) {
        return APPLYING.containsKey(id) || KEPT.contains(id);
    }

    static void forgetAll() {
        APPLYING.clear();
        KEPT.clear();
    }
}
