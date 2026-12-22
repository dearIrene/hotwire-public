package dev.moon.hotwire.library.fixtures;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public final class LibConfig implements Supplier<Object> {
    public static final Map<Class<?>, LibConfig> HOLDERS = new HashMap<>();
    public static final List<LibConfig> ALL = new ArrayList<>();

    private final Object config;

    public LibConfig(Object config) {
        this.config = config;
    }

    @Override
    public Object get() {
        return this.config;
    }
}
