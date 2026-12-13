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
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LaunchSteps {
    private static final Logger LOGGER = LoggerFactory.getLogger(LaunchSteps.class);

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
                        setUp.put(id, GameParts.getLifecycle().runSetup(id, GameRegistrations.getJournal(),
                                Minecraft.getInstance()));
                        LOGGER.info("[Hotwire] {}'s client-started listeners ran: {}", id, setUp.get(id));
                    }
                }));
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
