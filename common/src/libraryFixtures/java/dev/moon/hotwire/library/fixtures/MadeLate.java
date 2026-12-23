package dev.moon.hotwire.library.fixtures;

import java.util.AbstractList;
import java.util.List;
import kotlin.Lazy;

public final class MadeLate extends AbstractList<Object> {
    private boolean made;
    @SuppressWarnings("UnusedVariable")
    private final Lazy<List<Object>> all = () -> this.made;

    public boolean isMade() {
        return this.made;
    }

    @Override
    public Object get(int index) {
        this.made = true;
        return "made";
    }

    @Override
    public int size() {
        this.made = true;
        return 1;
    }
}
