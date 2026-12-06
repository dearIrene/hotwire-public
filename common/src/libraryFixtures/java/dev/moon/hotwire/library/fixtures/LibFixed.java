package dev.moon.hotwire.library.fixtures;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LibFixed {
    @SuppressWarnings("NonFinalStaticField")
    public static List<Object> records = List.of();

    public static final Map<String, Object> BY_NAME = new HashMap<>();

    private LibFixed() {
    }
}
