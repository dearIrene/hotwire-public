package dev.moon.hotwire.api;

import java.util.List;
import java.util.UUID;

public record OtherPlayer(UUID id, String name, boolean sharing, List<Mod> mods) {
    public record Mod(String id, boolean on, String version, String project) {
    }

    public OtherPlayer {
        mods = List.copyOf(mods);
    }
}
