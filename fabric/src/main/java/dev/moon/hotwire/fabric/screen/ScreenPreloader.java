package dev.moon.hotwire.fabric.screen;

import dev.moon.hotwire.fabric.registration.WorldContent;
import dev.moon.hotwire.jar.ModRoots;
import dev.moon.hotwire.jvm.ReleasePart;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ScreenPreloader {
    private static final Logger LOGGER = LoggerFactory.getLogger(ScreenPreloader.class);
    private static final long DELAY_SECONDS = 15;

    private static final List<String> FOLDERS = List.of("dev/moon/hotwire/ui", "dev/moon/hotwire/fabric/screen",
            "dev/moon/hotwire/store", "dev/moon/hotwire/modrinth", "dev/moon/hotwire/fabric/store");
    private static final String LEFT_OUT = "dev/moon/hotwire/ui/dev/";

    private ScreenPreloader() {
    }

    @SuppressWarnings("ThreadPriorityCheck")
    public static void start() {
        Thread.ofPlatform().name("hotwire-screen-ahead").daemon().priority(Thread.MIN_PRIORITY).start(() -> {
            try {
                TimeUnit.SECONDS.sleep(DELAY_SECONDS);
                long began = System.nanoTime();
                int loaded = load();
                LOGGER.info("[Hotwire] the screen's {} classes were loaded ahead in {} ms", loaded,
                        (System.nanoTime() - began) / 1_000_000);

                WorldContent.findNoted(List.of());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                LOGGER.info("[Hotwire] the registries could not be read ahead: {}", e.toString());
            }
        });
    }

    private static int load() {
        ClassLoader loader = ScreenPreloader.class.getClassLoader();
        int loaded = 0;

        Deque<ModContainer> mods = new ArrayDeque<>();
        FabricLoader.getInstance().getModContainer("hotwire").ifPresent(mods::add);
        while (!mods.isEmpty()) {
            ModContainer mod = mods.poll();
            mods.addAll(mod.getContainedMods());
            for (Path root : ModRoots.of(mod)) {
                loaded += loadUnder(root, loader);
            }
        }
        Path part = ReleasePart.findPath();
        if (part != null) {
            try (FileSystem jar = FileSystems.newFileSystem(part)) {
                loaded += loadUnder(jar.getPath("/"), loader);
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the screen's classes in {} could not be listed: {}", part, e.toString());
            }
        }
        return loaded;
    }

    private static int loadUnder(Path root, ClassLoader loader) {
        int loaded = 0;
        for (String folder : FOLDERS) {
            Path start = root.resolve(folder);
            if (!Files.isDirectory(start)) {
                continue;
            }
            List<String> names;
            try (Stream<Path> files = Files.walk(start)) {
                names = files.map(file -> root.relativize(file).toString().replace('\\', '/'))
                        .filter(name -> name.endsWith(".class") && !name.startsWith(LEFT_OUT)).toList();
            } catch (IOException | RuntimeException e) {
                LOGGER.info("[Hotwire] the screen's classes could not be listed: {}", e.toString());
                continue;
            }
            for (String name : names) {
                try {
                    Class.forName(name.substring(0, name.length() - ".class".length()).replace('/', '.'), false,
                            loader);
                    loaded++;
                } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
                }
            }
        }
        return loaded;
    }
}
