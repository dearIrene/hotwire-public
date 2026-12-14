package dev.moon.hotwire.config;

import java.util.List;

public record SettingOption(String id, String label, List<Choice> choices, int chosen, boolean enabled) {
    public SettingOption(String id, String label, List<Choice> choices, int chosen) {
        this(id, label, choices, chosen, true);
    }

    public SettingOption {
        choices = List.copyOf(choices);
        if (chosen < 0 || chosen >= choices.size()) {
            throw new IllegalArgumentException("Option " + id + " has no choice " + chosen + ".");
        }
    }

    public record Choice(String label, String explains) {
    }
}
