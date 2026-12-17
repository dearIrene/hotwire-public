package dev.moon.hotwire.fabric.registration;

import java.util.Iterator;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class HoldWork {
    private static final Logger LOGGER = LoggerFactory.getLogger(HoldWork.class);

    private final Queue<Handed> atNextHold = new ConcurrentLinkedQueue<>();

    private final Queue<Runnable> atFrameEdge = new ConcurrentLinkedQueue<>();
    private final AtomicLong frameEdges = new AtomicLong();

    private int depth;

    public void runAtNextHold(Runnable work) {
        this.atNextHold.add(new Handed(Thread.currentThread(), work));
    }

    @SuppressWarnings("ReferenceEquality")
    public void dropNextHold() {
        Thread mine = Thread.currentThread();
        this.atNextHold.removeIf(handed -> handed.by() == mine);
    }

    @SuppressWarnings("ReferenceEquality")
    void runNextHoldWork() {
        Thread mine = Thread.currentThread();

        for (Iterator<Handed> walk = this.atNextHold.iterator(); walk.hasNext();) {
            Handed handed = walk.next();
            if (handed.by() == mine && this.atNextHold.remove(handed)) {
                handed.work().run();
            }
        }
    }

    private record Handed(Thread by, Runnable work) {
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public void runAtFrameEdge() {
        this.frameEdges.incrementAndGet();
        this.depth++;
        try {
            for (Runnable hold = this.atFrameEdge.poll(); hold != null; hold = this.atFrameEdge.poll()) {
                try {
                    hold.run();
                } catch (RuntimeException e) {
                    LOGGER.error("[Hotwire] the game thread's hold threw", e);
                }
            }
        } finally {
            this.depth--;
        }
    }

    boolean isInsideEdgeWork() {
        return this.depth > 1;
    }

    public void runNextAtFrameEdge(Runnable work) {
        this.atFrameEdge.add(work);
    }

    public long countFrames() {
        return this.frameEdges.get();
    }
}
