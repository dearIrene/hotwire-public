package dev.moon.hotwire.registration;

import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class NamespacedMaps {
    private static final Logger LOGGER = LoggerFactory.getLogger(NamespacedMaps.class);

    private NamespacedMaps() {
    }

    @SuppressWarnings("unchecked")
    static void removeFrom(ModSearch search, Map<?, ?> map) {
        Map<Object, Object> entries = (Map<Object, Object>) map;
        try {
            if (CollectionParts.takesNoPut(entries) || !hasNamespacedKey(search, entries)) {
                return;
            }
            for (Map.Entry<Object, Object> entry : Wrappers.copyEntries(entries)) {
                String mod = findMod(search, entry);
                if (mod != null && !ElementTakes.isGameEntry(entry.getKey(), entry.getValue())
                        && entries.remove(entry.getKey(), entry.getValue())) {
                    search.getRemovalsOf(mod).add(new Removal.InMap(entries, entry.getKey(), entry.getValue()));
                }
            }
        } catch (UnsupportedOperationException | IllegalStateException e) {
            LOGGER.info("[Hotwire] {} keeps {}'s entries: it cannot change", map.getClass().getName(),
                    search.getMods());
        }
    }

    private static @Nullable String findMod(ModSearch search, Map.Entry<Object, Object> entry) {
        ElementOwners owners = search.getOwners();
        return owners.isRegistered(entry.getKey()) || owners.isRegistered(entry.getValue()) ? null
                : owners.findModNamespaceOf(entry.getKey(), entry.getValue());
    }

    @SuppressWarnings("unchecked")
    static boolean isOfAny(ModSearch search, Map<?, ?> map) {
        return map.size() <= LookRoots.LARGEST && hasNamespacedKey(search, (Map<Object, Object>) map)
                && !CollectionParts.takesNoPut(map);
    }

    private static boolean hasNamespacedKey(ModSearch search, Map<Object, Object> entries) {
        ElementOwners owners = search.getOwners();
        boolean[] found = new boolean[1];
        try {
            Wrappers.forEachEntry(entries,
                    (key, value) -> found[0] = found[0] || owners.findModNamespaceOf(key, value) != null);
            return found[0];
        } catch (RuntimeException e) {
            return true;
        }
    }
}
