package dev.moon.hotwire.api;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

public interface BrokenModSearchRun {
    enum Phase { SWITCHING, ASKING, RESTORING, DONE }

    enum Outcome { FOUND, TIED, NONE, STOPPED, FAILED }

    Phase getPhase();

    int getRound();

    int getRounds();

    List<String> getTested();

    List<String> getOffNow();

    List<String> getQuestion();

    boolean answer(boolean stillBroken);

    boolean needsWorldReopen();

    void allowWorldReopen();

    void leaveWorldClosed();

    boolean stop();

    @Nullable Outcome getOutcome();

    List<String> getNamed();

    List<String> getEndLines();

    void turnBackOn();

    void leaveOff();

    String writeReport();

    CompletableFuture<Path> writeReport(String why);
}
