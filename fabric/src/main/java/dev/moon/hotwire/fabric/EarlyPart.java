package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.engine.EarlyFlags;
import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.jvm.JvmAccessException;
import dev.moon.hotwire.jvm.ReleasePart;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class EarlyPart {
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyPart.class);

    private static final String INDEX = "META-INF/jars/hotwire-game.txt";
    private static final String CORE = "META-INF/jars/hotwire-core.jar";

    private EarlyPart() {
    }

    static void addPart() {
        try {
            putPart();
        } catch (IOException e) {
            throw new UncheckedIOException("Hotwire could not put its part for this game version in place", e);
        } catch (VersionParsingException e) {
            throw new IllegalStateException("Hotwire's list of its parts has a version range the loader cannot read",
                    e);
        }
        beginFlags();
    }

    private static void beginFlags() {
        try {
            if (LaunchSupport.isFabricOwn() && !CrashedStartsPlugin.decideNow()) {
                FabricLoader loader = FabricLoader.getInstance();
                EarlyFlags.begin(reachJvm(loader), loader, EarlyPart.class.getClassLoader());
            }
        } catch (JvmAccessException | RuntimeException | LinkageError e) {
            LOGGER.debug("[Hotwire] the classes before the pre-launch load without their mod's flag: {}", e.toString());
        }
    }

    static Instrumentation reachJvm(FabricLoader fabric) throws JvmAccessException {
        Path jar = fabric.getModContainer("hotwire")
                .flatMap(mod -> mod.getOrigin().getPaths().stream().findFirst()).orElse(null);
        return JvmAccess.getInstrumentation(jar, fabric.getGameDir().resolve("hotwire").resolve("agent"));
    }

    private static void putPart() throws IOException, VersionParsingException {
        FabricLoader loader = FabricLoader.getInstance();
        ModContainer hotwire = loader.getModContainer("hotwire").orElse(null);
        ModContainer game = loader.getModContainer("minecraft").orElse(null);
        if (hotwire == null || game == null) {
            return;
        }
        Version running = game.getMetadata().getVersion();
        for (Path root : hotwire.getRootPaths()) {
            Path index = root.resolve(INDEX);
            if (!Files.isRegularFile(index)) {
                continue;
            }
            for (String line : Files.readAllLines(index, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab > 0 && VersionPredicate.parse(line.substring(tab + 1)).test(running)) {
                    Path part = copyOut(root.resolve(line.substring(0, tab)),
                            loader.getGameDir().resolve("hotwire").resolve("parts"));
                    if (loader.isDevelopmentEnvironment()) {
                        part = DevNames.rewrite(part, root.resolve(CORE));
                    }
                    ReleasePart.setPath(part);
                    FabricLauncherBase.getLauncher().addToClassPath(part);
                    return;
                }
            }
            throw new IllegalStateException("Hotwire has no part for Minecraft " + running.getFriendlyString());
        }
    }

    private static Path copyOut(Path part, Path folder) throws IOException {
        byte[] bytes = Files.readAllBytes(part);
        CRC32 sum = new CRC32();
        sum.update(bytes);
        String base = part.getFileName().toString().replace(".jar", "");
        String own = base + "-" + Long.toHexString(sum.getValue()) + ".jar";
        Path out = folder.resolve(own);
        if (!isWhole(out, bytes)) {
            try {
                AtomicFiles.write(out, bytes);
            } catch (IOException e) {
                if (!isWhole(out, bytes)) {
                    throw e;
                }
            }
        }
        try (DirectoryStream<Path> older = Files.newDirectoryStream(folder, base + "-*.jar")) {
            for (Path other : older) {
                if (!other.getFileName().toString().equals(own)) {
                    deleteOlder(other);
                }
            }
        }
        return out;
    }

    private static boolean isWhole(Path out, byte[] bytes) throws IOException {
        return Files.isRegularFile(out) && Files.size(out) == bytes.length
                && Arrays.equals(Files.readAllBytes(out), bytes);
    }

    private static void deleteOlder(Path part) {
        try {
            Files.deleteIfExists(part);
        } catch (IOException e) {
            LOGGER.debug("[Hotwire] the older part {} stays: {}", part, e.toString());
        }
    }
}
