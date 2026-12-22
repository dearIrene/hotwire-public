package dev.moon.hotwire.redefine;

import dev.moon.hotwire.seam.Games;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

public final class MissedDressings {
    private static final Map<String, Set<String>> MISSED = new ConcurrentHashMap<>();

    private static final Map<String, Set<String>> IN_RELOADS = new ConcurrentHashMap<>();

    private MissedDressings() {
    }

    static void noteFirstCall(String className, String mixin) {
        if (!Games.isStarted() || Games.getNow().isReloadMaking()) {
            IN_RELOADS.computeIfAbsent(className, any -> ConcurrentHashMap.newKeySet()).add(mixin);
        }
    }

    public static void onReloadBegun() {
        IN_RELOADS.forEach((className, mixins) -> mixins.stream().filter(HandlerGuards::isOff).forEach(mixin ->
                MISSED.computeIfAbsent(className, any -> ConcurrentHashMap.newKeySet()).add(mixin)));
    }

    static void note(String className, String mixin) {
        Set<String> known = MISSED.get(className);
        if ((known == null || !known.contains(mixin)) && Games.isStarted() && Games.getNow().isReloadMaking()) {
            MISSED.computeIfAbsent(className, any -> ConcurrentHashMap.newKeySet()).add(mixin);
        }
    }

    public static boolean isMissedBy(String className, Set<String> owns) {
        return MISSED.getOrDefault(className, Set.of()).stream()
                .anyMatch(mixin -> owns.contains(mixin.replace('.', '/')));
    }

    public static boolean isDue(String className, Predicate<String> isOff) {
        return !MISSED.getOrDefault(className, Set.of()).stream().allMatch(isOff);
    }

    public static void forget(Collection<String> classNames) {
        classNames.forEach(name -> MISSED.computeIfPresent(name, (any, mixins) -> {
            mixins.removeIf(mixin -> !HandlerGuards.isOff(mixin));
            return mixins.isEmpty() ? null : mixins;
        }));
    }
}
