package dev.moon.hotwire.plan;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class LiveCopies {
    private static final Map<String, Set<String>> OWN_IDS = new ConcurrentHashMap<>();

    private LiveCopies() {
    }

    public static void learnIds(Map<String, String> liveIdOfId) {
        liveIdOfId.forEach((id, live) -> OWN_IDS.computeIfAbsent(live, any -> ConcurrentHashMap.newKeySet())
                .add(id));
    }

    public static Set<String> findOwnIds(String liveId) {
        return OWN_IDS.getOrDefault(liveId, Set.of());
    }

    public static List<String> findCopiesOf(String id) {
        return OWN_IDS.entrySet().stream().filter(copy -> copy.getValue().contains(id)).map(Map.Entry::getKey)
                .toList();
    }
}
