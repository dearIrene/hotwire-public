package dev.moon.hotwire.library.fixtures;

import java.util.ArrayList;
import java.util.List;

public final class LibRecord {
    public static final List<LibRecord> ALL = new ArrayList<>();

    public final Object target;

    public LibRecord(Object target) {
        this.target = target;
    }
}
