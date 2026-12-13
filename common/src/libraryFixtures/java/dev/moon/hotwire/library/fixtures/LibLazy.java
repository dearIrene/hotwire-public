package dev.moon.hotwire.library.fixtures;

import java.util.LinkedHashMap;
import java.util.Map;

public final class LibLazy {
    public static final Map<String, Object> DRAWN = new LinkedHashMap<>();

    private LibLazy() {
    }

    public static void draw(String name, Object drawn) {
        DRAWN.put(name, drawn);
    }
}
