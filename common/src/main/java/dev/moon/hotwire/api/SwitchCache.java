package dev.moon.hotwire.api;

public record SwitchCache(int done, int of, boolean running, long savedBytes, long estimatedBytes, long millisLeft,
        long folderBytes, long limitBytes, boolean outdated) {
}
