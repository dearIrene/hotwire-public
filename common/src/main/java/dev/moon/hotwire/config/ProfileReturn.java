package dev.moon.hotwire.config;

import dev.moon.hotwire.config.ProfileStore.ProfilePlan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class ProfileReturn {
    public record Back(@Nullable String profile, ProfilePlan plan) {
    }

    private @Nullable String to;
    private @Nullable String from;
    private Map<String, Boolean> mods = Map.of();

    public void note(ProfileStore profiles, String name, List<String> installed, Predicate<String> on) {
        String current = profiles.getCurrent();
        if (this.to == null || !this.to.equals(current)) {
            this.from = current;
            Map<String, Boolean> now = new LinkedHashMap<>();
            installed.forEach(id -> now.put(id, on.test(id)));
            this.mods = now;
        }
        this.to = name;
    }

    public @Nullable Back take(ProfileStore profiles, List<String> installed, Predicate<String> on) {
        String left = this.to;
        this.to = null;
        if (left == null || !left.equals(profiles.getCurrent())) {
            return null;
        }
        String back = this.from;
        if (back != null && profiles.getNames().contains(back)) {
            return new Back(back, profiles.planFor(back, installed, on));
        }

        List<String> off = new ArrayList<>();
        List<String> onNow = new ArrayList<>();
        for (String id : installed) {
            Boolean was = this.mods.get(id);
            if (was != null && was != on.test(id)) {
                (was ? onNow : off).add(id);
            }
        }
        return new Back(null, new ProfilePlan(off, onNow));
    }
}
