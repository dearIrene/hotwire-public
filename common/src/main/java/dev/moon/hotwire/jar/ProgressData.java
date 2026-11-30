package dev.moon.hotwire.jar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;

public final class ProgressData {
    private static final Set<String> KINDS = Set.of("advancement", "advancements", "recipe", "recipes");

    private ProgressData() {
    }

    public static Set<String> findNamespaces(Path jar) {
        Set<String> found = new HashSet<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            zip.stream().forEach(entry -> {
                String[] parts = entry.getName().split("/", 4);
                if (parts.length == 4 && parts[0].equals("data") && KINDS.contains(parts[2])) {
                    found.add(parts[1]);
                }
            });
        } catch (IOException | RuntimeException e) {
            return Set.of();
        }
        return found;
    }
}
