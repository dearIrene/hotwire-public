package dev.moon.hotwire.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record ModState(String id, String name, String version, boolean on, boolean offSinceStart, boolean switchable,
        String blocked, @Nullable String copyOf, boolean library, boolean crashedOff, List<String> authors) {
    public ModState {
        authors = List.copyOf(authors);
    }
}
