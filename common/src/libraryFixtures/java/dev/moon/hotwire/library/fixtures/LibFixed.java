package dev.moon.hotwire.library.fixtures;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LibFixed {
    @SuppressWarnings("NonFinalStaticField")
    public static List<Object> records = List.of();

    @SuppressWarnings("NonFinalStaticField")
    public static List<Object> enums = List.of();

    public static final Map<String, Object> BY_NAME = new HashMap<>();

    public enum LibEnum {
        ONE
    }

    private LibFixed() {
    }
}
