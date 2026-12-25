package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.engine.DisabledJars;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.jar.ProgressData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.jspecify.annotations.Nullable;

public final class OffModProgress {
    private static volatile @Nullable Set<String> namespaces = Set.of();

    private OffModProgress() {
    }

    public static void read() {
        try {
            Set<String> found = new HashSet<>();
            for (ModContainer hidden : LoaderModList.getHiddenContainers().values()) {
                if (hidden.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                    for (Path jar : hidden.getOrigin().getPaths()) {
                        if (Files.isRegularFile(jar)) {
                            found.addAll(ProgressData.findNamespaces(jar));
                        }
                    }
                }
            }
            for (Path jar : findDisabled()) {
                found.addAll(ProgressData.findNamespaces(jar));
            }
            namespaces = Set.copyOf(found);
        } catch (IOException | RuntimeException e) {
            namespaces = null;
        }
    }

    private static List<Path> findDisabled() throws IOException {
        try (Stream<Path> files = Files.list(ModsFolder.find(FabricLoader.getInstance()))) {
            return files.filter(file -> file.getFileName().toString().endsWith(DisabledJars.SUFFIX)).toList();
        }
    }

    public static boolean isOfOffMod(String namespace) {
        Set<String> known = namespaces;
        return known == null || known.contains(namespace);
    }
}
