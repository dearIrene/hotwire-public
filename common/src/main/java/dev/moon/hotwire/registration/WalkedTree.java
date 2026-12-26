package dev.moon.hotwire.registration;

import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public record WalkedTree(Set<String> mods, Set<String> off) {
    public static WalkedTree of(Set<String> mods, Predicate<String> isOff) {
        return new WalkedTree(Set.copyOf(mods), findOff(mods, isOff));
    }

    public boolean isStill(Predicate<String> isOff) {
        return findOff(this.mods, isOff).equals(this.off);
    }

    private static Set<String> findOff(Set<String> mods, Predicate<String> isOff) {
        return mods.stream().filter(isOff).collect(Collectors.toUnmodifiableSet());
    }
}
