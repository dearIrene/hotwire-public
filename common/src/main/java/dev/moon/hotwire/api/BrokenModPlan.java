package dev.moon.hotwire.api;

import java.util.List;

public record BrokenModPlan(List<String> tested, List<Skip> skipped, int rounds) {
    public record Skip(String modId, String why) {
    }
}
