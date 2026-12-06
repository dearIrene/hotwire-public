package dev.moon.hotwire.api;

import org.jspecify.annotations.Nullable;

public record PendingTask(String modId, String name, Kind kind, @Nullable String oldVersion,
        @Nullable String newVersion, @Nullable String oldJar, @Nullable String newJar, long queuedAtMillis,
        String closeFailure) {
    public enum Kind {
        UPDATE,

        REVERTABLE,

        COPIED,

        OFF_AT_START
    }
}
