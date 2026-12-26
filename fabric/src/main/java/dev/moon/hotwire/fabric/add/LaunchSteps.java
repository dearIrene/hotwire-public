package dev.moon.hotwire.fabric.add;

import dev.moon.hotwire.add.EntrypointLists;
import dev.moon.hotwire.add.HostLists;
import dev.moon.hotwire.fabric.GameParts;

import dev.moon.hotwire.redefine.ArrivingClasses;
import dev.moon.hotwire.registration.GameRegistrations;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LaunchSteps {
    private static final Logger LOGGER = LoggerFactory.getLogger(LaunchSteps.class);

    private static final Map<String, List<String>> RAN_EARLY = new ConcurrentHashMap<>();

    private static final Map<String, List<String>> TOLD = new ConcurrentHashMap<>();

    public record Step(String name, Runnable work) {
    }

    private LaunchSteps() {
    }

    public static List<Step> planAfterStart(List<String> ids, Function<String, @Nullable Class<?>> findLoaded,
            Map<String, List<String>> setUp) {
        return List.of(
                new Step("host lists", () -> HostLists.join(ids)),
                new Step("entrypoint lists", () -> EntrypointLists.join(ids, findLoaded)),
                new Step("client commands", GameParts.getCommands()::rebuildClientCommands),
                new Step("client-started listeners", () -> {
                    for (String id : ids) {
                        List<String> early = RAN_EARLY.remove(id);
                        setUp.put(id, early != null ? early : runClientStarted(id));
                    }
                }));
    }

    static void tellStartFirst(List<String> ids) {
        ids.forEach(id -> TOLD.put(id, GameParts.getLifecycle().tellStart(id, GameRegistrations.getJournal(),
                Minecraft.getInstance())));
    }

    static void runClientStartedFirst(List<String> ids) {
        ids.forEach(id -> RAN_EARLY.put(id, runClientStarted(id)));
    }

    static void forgetEarly(List<String> ids) {
        ids.forEach(RAN_EARLY::remove);
        ids.forEach(TOLD::remove);
    }

    private static List<String> runClientStarted(String id) {
        List<String> ran = new ArrayList<>(TOLD.getOrDefault(id, List.of()));
        TOLD.remove(id);
        ran.addAll(GameParts.getLifecycle().runSetup(id, GameRegistrations.getJournal(), Minecraft.getInstance()));
        LOGGER.info("[Hotwire] {}'s client-started listeners ran: {}", id, ran);
        return ran;
    }

    public static void run(String what, List<Step> steps, Set<String> skipped) {
        List<String> ran = new ArrayList<>();
        for (Step step : steps) {
            if (skipped.contains(step.name())) {
                continue;
            }

            ArrivingClasses.runStart(step.work());
            ran.add(step.name());
        }
        LOGGER.info("[Hotwire] {}: launch steps {}{}", what, ran, skipped.isEmpty() ? "" : ", skipped " + skipped);
    }
}
