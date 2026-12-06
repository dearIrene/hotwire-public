package dev.moon.hotwire.api;

public record SwitchEntry(String modId, boolean off, long atMillis, Cause cause, String by) {
    public enum Cause { PLAYER, MOD, PROFILE, ANTI_CRASH, UPDATE }
}
