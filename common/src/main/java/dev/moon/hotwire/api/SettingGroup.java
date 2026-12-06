package dev.moon.hotwire.api;

import java.util.List;

public record SettingGroup(String title, String note, List<Setting> settings) {
    public record Setting(String id, String name, List<Choice> choices, int chosen) {
        public Setting {
            choices = List.copyOf(choices);
        }
    }

    public record Choice(String name, String explains) {
    }

    public SettingGroup {
        settings = List.copyOf(settings);
    }
}
