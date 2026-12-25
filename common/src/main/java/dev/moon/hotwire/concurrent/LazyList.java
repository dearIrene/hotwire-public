package dev.moon.hotwire.concurrent;

import java.util.AbstractList;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

public final class LazyList<E> extends AbstractList<E> {
    private @Nullable Supplier<List<E>> maker;
    private List<E> made = List.of();

    public LazyList(Supplier<List<E>> maker) {
        this.maker = maker;
    }

    private synchronized List<E> make() {
        Supplier<List<E>> making = this.maker;
        if (making != null) {
            this.maker = null;
            this.made = making.get();
        }
        return this.made;
    }

    public synchronized boolean isMade() {
        return this.maker == null;
    }

    @Override
    public E get(int index) {
        return make().get(index);
    }

    @Override
    public int size() {
        return make().size();
    }
}
