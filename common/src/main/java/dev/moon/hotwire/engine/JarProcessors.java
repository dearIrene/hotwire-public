package dev.moon.hotwire.engine;

import dev.moon.hotwire.api.JarProcessor;
import dev.moon.hotwire.api.Registration;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.switching.Listeners;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JarProcessors {
    private static final Logger LOGGER = LoggerFactory.getLogger(JarProcessors.class);
    private static final Listeners<JarProcessor> PROCESSORS = new Listeners<>();
    private static final long WAIT_SECONDS = 60;

    private JarProcessors() {
    }

    static Registration add(JarProcessor processor) {
        return PROCESSORS.add(processor, Owners.findModOrShipper(processor.getClass()));
    }

    public static synchronized Path process(Path jar) {
        HotwireEngine engine = EngineApi.findEngine();
        if (PROCESSORS.isEmpty() || engine == null
                || jar.toAbsolutePath().normalize().startsWith(ModsFolder.find(FabricLoader.getInstance()))) {
            return jar;
        }
        Path[] now = {jar};
        PROCESSORS.tell("a jar's processing", engine::isOn, processor -> now[0] = processOne(processor, now[0]));
        return now[0];
    }

    private static Path processOne(JarProcessor processor, Path jar) {
        String who = Objects.requireNonNullElse(PROCESSORS.findRunning(), "a mod");
        CompletableFuture<Optional<Path>> made = new CompletableFuture<>();
        Thread worker = Thread.ofPlatform().name("hotwire-jar-processor").daemon()
                .uncaughtExceptionHandler((thread, error) -> made.completeExceptionally(error))
                .start(() -> {
                    try {
                        made.complete(Objects.requireNonNullElse(processor.process(jar), Optional.empty()));
                    } catch (IOException e) {
                        made.completeExceptionally(e);
                    }
                });
        Path given;
        try {
            given = made.get(WAIT_SECONDS, TimeUnit.SECONDS).orElse(jar);
        } catch (ExecutionException | TimeoutException e) {
            worker.interrupt();
            LOGGER.warn("[Hotwire] {}'s jar processor failed or took over {} s with {}, so it goes in unchanged", who,
                    WAIT_SECONDS, jar.getFileName(), e);
            return jar;
        } catch (InterruptedException e) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            return jar;
        }
        if (given.equals(jar)) {
            return jar;
        }

        ModManifest before = JarLookup.findManifest(jar);
        ModManifest after = JarLookup.findManifest(given);
        if (after == null || !given.toString().endsWith(".jar")
                || (before != null && !before.id().equals(after.id()))) {
            LOGGER.warn("[Hotwire] {}'s jar processor gave back {} for {}, which is not the same Fabric mod, so it goes"
                    + " in unchanged", who, given, jar.getFileName());
            return jar;
        }
        LOGGER.info("[Hotwire] {}'s jar processor changed {} into {}", who, jar.getFileName(), given);
        return given;
    }
}
