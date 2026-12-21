package dev.moon.hotwire.engine;

import dev.moon.hotwire.jar.ModRoots;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

public final class ModShaderFiles {
    private static final Map<String, Boolean> SHIPS = new ConcurrentHashMap<>();
    private static final Set<String> FOLDERS = Set.of("shaders", "post_effect");

    private ModShaderFiles() {
    }

    public static boolean isAnyIn(Collection<String> mods) {
        return mods.stream().anyMatch(mod -> SHIPS.computeIfAbsent(mod, ModShaderFiles::ships));
    }

    private static boolean ships(String mod) {
        ModContainer container = FabricLoader.getInstance().getModContainer(mod).orElse(null);
        if (container == null) {
            return true;
        }
        for (Path root : ModRoots.of(container)) {
            Path assets = root.resolve("assets");
            if (!Files.isDirectory(assets)) {
                continue;
            }
            try (Stream<Path> found = Files.find(assets, 2, (path, attributes) -> attributes.isDirectory()
                    && path.getFileName() != null && FOLDERS.contains(path.getFileName().toString()))) {
                if (found.findAny().isPresent()) {
                    return true;
                }
            } catch (IOException | RuntimeException e) {
                return true;
            }
        }
        return false;
    }
}
