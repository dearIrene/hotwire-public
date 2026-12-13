package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.jvm.ReleasePart;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyPart implements LanguageAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyPart.class);

    private static final String INDEX = "META-INF/jars/hotwire-game.txt";

    public EarlyPart() {
        try {
            addPart();
        } catch (IOException e) {
            throw new UncheckedIOException("Hotwire could not put its part for this game version in place", e);
        } catch (VersionParsingException e) {
            throw new IllegalStateException("Hotwire's list of its parts has a version range the loader cannot read",
                    e);
        }
    }

    private static void addPart() throws IOException, VersionParsingException {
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
        if (!Files.isRegularFile(out) || Files.size(out) != bytes.length) {
            try {
                AtomicFiles.write(out, bytes);
            } catch (IOException e) {
                if (!Files.isRegularFile(out) || Files.size(out) != bytes.length) {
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

    private static void deleteOlder(Path part) {
        try {
            Files.deleteIfExists(part);
        } catch (IOException e) {
            LOGGER.debug("[Hotwire] the older part {} stays: {}", part, e.toString());
        }
    }

    @Override
    public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
        throw new LanguageAdapterException("Hotwire's part adapter makes no entrypoints: " + value);
    }
}
