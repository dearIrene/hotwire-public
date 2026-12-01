package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.engine.DisabledJars;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.jar.ProgressData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;

public final class OffModProgress {
    private static volatile Set<String> namespaces = Set.of();

    private OffModProgress() {
    }

    public static void read() {
        Set<String> found = new HashSet<>();
        for (ModContainer hidden : LoaderModList.getHiddenContainers().values()) {
            if (hidden.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                hidden.getOrigin().getPaths().stream().filter(Files::isRegularFile)
                        .forEach(jar -> found.addAll(ProgressData.findNamespaces(jar)));
            }
        }
        try (Stream<Path> files = Files.list(ModsFolder.find(FabricLoader.getInstance()))) {
            files.filter(file -> file.getFileName().toString().endsWith(DisabledJars.SUFFIX))
                    .forEach(jar -> found.addAll(ProgressData.findNamespaces(jar)));
        } catch (IOException | RuntimeException e) {
        }
        namespaces = Set.copyOf(found);
    }

    public static boolean isOfOffMod(String namespace) {
        return namespaces.contains(namespace);
    }
}
