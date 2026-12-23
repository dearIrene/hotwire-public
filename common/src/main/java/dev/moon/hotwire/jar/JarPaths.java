package dev.moon.hotwire.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class JarPaths {
    private JarPaths() {
    }

    public static List<Path> findKeysOf(Path path, Map<Path, Path> realFolders) {
        Path normal = path.toAbsolutePath().normalize();
        Path folder = normal.getParent();
        if (folder == null || normal.getFileName().toString().indexOf('~') >= 0 || Files.isSymbolicLink(normal)) {
            return findKeysOf(path);
        }
        Path real = realFolders.computeIfAbsent(folder, one -> findKeysOf(one).getLast())
                .resolve(normal.getFileName());
        return real.equals(normal) ? List.of(normal) : List.of(normal, real);
    }

    public static List<Path> findKeysOf(Path path) {
        Path normal = path.toAbsolutePath().normalize();
        try {
            Path real = normal.toRealPath();
            return real.equals(normal) ? List.of(normal) : List.of(normal, real);
        } catch (IOException | SecurityException e) {
            return List.of(normal);
        }
    }
}
