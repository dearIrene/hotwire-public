package dev.moon.hotwire.concurrent;

import org.jspecify.annotations.Nullable;

public final class Steps {
    private Steps() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static void runEach(Runnable... steps) {
        @Nullable Throwable first = null;
        for (Runnable step : steps) {
            try {
                step.run();
            } catch (RuntimeException | LinkageError e) {
                if (first == null) {
                    first = e;
                } else if (first != e) {
                    first.addSuppressed(e);
                }
            }
        }
        if (first instanceof RuntimeException thrown) {
            throw thrown;
        }
        if (first instanceof LinkageError thrown) {
            throw thrown;
        }
    }
}
