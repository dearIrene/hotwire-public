package dev.moon.hotwire.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

public record ModState(String id, String name, String version, boolean on, boolean offSinceStart, boolean switchable,
        String blocked, @Nullable String copyOf, boolean library, boolean crashedOff, List<String> authors,
        @Nullable String nestedIn) {
    public ModState {
        authors = List.copyOf(authors);
    }

    public ModState(String id, String name, String version, boolean on, boolean offSinceStart, boolean switchable,
            String blocked, @Nullable String copyOf, boolean library, boolean crashedOff, List<String> authors) {
        this(id, name, version, on, offSinceStart, switchable, blocked, copyOf, library, crashedOff, authors, null);
    }
}
