package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.mixin.core.client.SimpleReloadInstanceAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.packs.resources.ReloadInstance;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OldPacks {
    private static final Logger LOGGER = LoggerFactory.getLogger(OldPacks.class);

    private static final long MOST_NANOS = TimeUnit.SECONDS.toNanos(30);
    private final List<Closing> waiting = new ArrayList<>();
    private @Nullable ReloadInstance last;

    private static final class Closing {
        final ReloadInstance reload;
        final Runnable close;
        final long until = System.nanoTime() + MOST_NANOS;

        int seen = -1;

        Closing(ReloadInstance reload, Runnable close) {
            this.reload = reload;
            this.close = close;
        }
    }

    void noteBegun(ReloadInstance reload) {
        this.last = reload;
    }

    public void close(Runnable close) {
        ReloadInstance reload = this.last;
        if (reload == null || (reload.done().isDone() && !reload.done().isCompletedExceptionally())) {
            close.run();
            return;
        }
        this.waiting.add(new Closing(reload, close));
    }

    void tick() {
        if (!this.waiting.isEmpty()) {
            this.waiting.removeIf(OldPacks::isClosed);
        }
    }

    private static boolean isClosed(Closing one) {
        boolean settled = one.reload.done().isDone();
        if (one.reload instanceof SimpleReloadInstanceAccessor tasks) {
            int ended = tasks.hotwire$getFinishedTasks().get();
            settled &= tasks.hotwire$getStartedTasks().get() == ended && ended == one.seen;
            one.seen = ended;
        }
        if (!settled && System.nanoTime() < one.until) {
            return false;
        }
        try {
            one.close.run();
        } catch (RuntimeException e) {
            LOGGER.warn("[Hotwire] the packs of an earlier reload did not close", e);
        }
        return true;
    }
}
