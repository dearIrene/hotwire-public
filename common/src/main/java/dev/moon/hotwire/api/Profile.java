package dev.moon.hotwire.api;

import java.util.List;

public record Profile(String name, List<String> modsOn, List<String> servers, boolean packs, boolean shader,
        boolean active) {
    public Profile {
        modsOn = List.copyOf(modsOn);
        servers = List.copyOf(servers);
    }

    public Profile(String name, List<String> modsOn, List<String> servers, boolean packs, boolean shader) {
        this(name, modsOn, servers, packs, shader, false);
    }
}
