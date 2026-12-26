package dev.moon.hotwire.fabric;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Manifest;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.launch.MappingConfiguration;
import net.fabricmc.loader.impl.lib.tinyremapper.NonClassCopyMode;
import net.fabricmc.loader.impl.lib.tinyremapper.OutputConsumerPath;
import net.fabricmc.loader.impl.lib.tinyremapper.TinyRemapper;
import net.fabricmc.loader.impl.lib.tinyremapper.TinyUtils;
import net.fabricmc.loader.impl.lib.tinyremapper.extension.mixin.MixinExtension;
import net.fabricmc.loader.impl.util.log.LogCategory;
import net.fabricmc.loader.impl.util.log.TinyRemapperLoggerAdapter;
import org.jspecify.annotations.Nullable;

final class DevNames {
    private static final String NAMESPACE = "Fabric-Mapping-Namespace";

    private static final String CLASS_PATH_FILE = "fabric.remapClasspathFile";

    private DevNames() {
    }

    static Path rewrite(Path part, Path core) throws IOException {
        MappingConfiguration names = FabricLauncherBase.getLauncher().getMappingConfiguration();
        String written = readNamespace(part);
        String running = names.getRuntimeNamespace();
        String listed = System.getProperty(CLASS_PATH_FILE);
        if (written == null || written.equals(running) || listed == null) {
            return part;
        }
        String base = part.getFileName().toString().replace(".jar", "-");

        Path out = Files.createTempFile(part.getParent(), base, "-" + running + ".jar");
        Files.delete(out);
        Path shared = Files.createTempFile("hotwire-core", ".jar");
        TinyRemapper remapper = TinyRemapper.newRemapper(new TinyRemapperLoggerAdapter(LogCategory.MOD_REMAP))
                .withMappings(TinyUtils.createMappingProvider(names.getMappings(), written, running))
                .renameInvalidLocals(false).extension(new MixinExtension()).build();
        try (OutputConsumerPath made = new OutputConsumerPath.Builder(out).build()) {
            Files.copy(core, shared, StandardCopyOption.REPLACE_EXISTING);
            List<Path> alongside = new ArrayList<>(List.of(shared));
            for (String jar : Files.readString(Path.of(listed)).split(File.pathSeparator, -1)) {
                alongside.add(Path.of(jar.strip()));
            }
            remapper.readClassPathAsync(alongside.toArray(Path[]::new)).join();
            remapper.readInputsAsync(null, part).join();
            made.addNonClassFiles(part, NonClassCopyMode.FIX_META_INF, remapper);
            remapper.apply(made);
        } finally {
            remapper.finish();
            Files.deleteIfExists(shared);
        }
        return out;
    }

    private static @Nullable String readNamespace(Path jar) throws IOException {
        try (FileSystem inside = FileSystems.newFileSystem(jar)) {
            Path manifest = inside.getPath("META-INF", "MANIFEST.MF");
            return new Manifest(Files.newInputStream(manifest)).getMainAttributes().getValue(NAMESPACE);
        }
    }
}
