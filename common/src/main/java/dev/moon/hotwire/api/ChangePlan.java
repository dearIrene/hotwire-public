package dev.moon.hotwire.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;

public interface ChangePlan {
    boolean canApply();

    Reason getReason();

    List<String> getLines();

    default List<String> getBlockers() {
        return canApply() && getReason() == Reason.NONE ? List.of() : getLines();
    }

    CompletableFuture<SwitchResult> accept();

    boolean needsReopen();

    boolean canWaitForNextStart();

    CompletableFuture<SwitchResult> acceptAtNextStart();

    void cancel();
}
