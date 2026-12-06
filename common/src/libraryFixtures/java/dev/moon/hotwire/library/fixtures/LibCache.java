package dev.moon.hotwire.library.fixtures;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LibCache {
    private static final int MOST = 256;

    public static final Map<String, Object> DRAWN = new LinkedHashMap<>(64, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Object> eldest) {
            return this.size() > MOST;
        }
    };

    private LibCache() {
    }
}
