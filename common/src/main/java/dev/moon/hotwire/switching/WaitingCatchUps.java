package dev.moon.hotwire.switching;

import dev.moon.hotwire.seam.Games;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

public final class WaitingCatchUps {
    private volatile boolean holding;
    private final List<IntSupplier> waiting = new ArrayList<>();
    private final List<IntSupplier> first = new ArrayList<>();

    public interface First extends IntSupplier {
    }

    public void hold(boolean hold) {
        if (hold) {
            this.clear();
        }
        this.holding = hold;
    }

    public synchronized void clear() {
        this.waiting.clear();
        this.first.clear();
    }

    @Nullable Consumer<IntSupplier> findHolder() {
        return this.holding ? this::add : null;
    }

    private synchronized void add(IntSupplier catchUp) {
        (catchUp instanceof First ? this.first : this.waiting).add(catchUp);
    }

    public synchronized int runFirst() {
        int failed = 0;
        for (IntSupplier catchUp : this.first) {
            failed += catchUp.getAsInt();
        }
        this.first.clear();
        return failed;
    }

    public synchronized int run() {
        int failed = this.runFirst();
        for (IntSupplier catchUp : this.waiting) {
            failed += catchUp.getAsInt();
            Games.getNow().drawHoldFrame();
        }
        this.waiting.clear();
        return failed;
    }
}
