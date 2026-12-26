package dev.moon.hotwire.engine;

import dev.moon.hotwire.config.Disk;
import dev.moon.hotwire.update.UpdateFolders;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class InstanceFolder {
    private static final Logger LOGGER = LoggerFactory.getLogger(InstanceFolder.class);

    private static final String WHERE = "where.txt";
    private static final List<String> MOVED = List.of("replaced", "taken-out");

    private static final Duration UNUSED_FOR = Duration.ofDays(30);
    private static @Nullable Path found;

    private InstanceFolder() {
    }

    public static synchronized UpdateFolders findUpdateFolders(Path mods) {
        Path apart = found;
        if (apart == null) {
            apart = find(mods);
            found = apart;
        }
        return UpdateFolders.ofMods(mods, apart);
    }

    private static Path find(Path mods) {
        Path beside = UpdateFolders.findBeside(mods);
        Path cache = CacheLimit.findCacheFolder().toAbsolutePath().normalize();
        Path root = cache.getParent();
        Path game = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        Path absolute = mods.toAbsolutePath().normalize();
        Path instance = absolute.getParent();
        if (root == null || cache.startsWith(game) || (instance != null && cache.startsWith(instance))) {
            return beside;
        }
        Path folders = root.resolve("instances");
        Path name = instance == null ? null : instance.getFileName();
        Path apart = folders.resolve(clean(name == null ? "game" : name.toString()) + "-"
                + Integer.toHexString(absolute.toString().hashCode()));
        try {
            Files.createDirectories(apart);
            Files.writeString(apart.resolve(WHERE), absolute.toString(), StandardCharsets.UTF_8);
            if (!moveOver(beside, apart)) {
                return beside;
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the update folders stay beside the mods: {}", e.toString());
            return beside;
        }
        deleteGone(folders, apart);
        return apart;
    }

    static boolean moveOver(Path beside, Path apart) throws IOException {
        Path swapper = beside.resolve("swapper");
        if (Files.isDirectory(swapper)) {
            for (Path file : list(swapper)) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    return false;
                }
            }
            Files.deleteIfExists(swapper);
        }
        for (String folder : MOVED) {
            Path from = beside.resolve(folder);
            if (!Files.isDirectory(from)) {
                continue;
            }
            Path to = apart.resolve(folder);
            Files.createDirectories(to);
            for (Path file : list(from)) {
                if (Files.isRegularFile(file) && !Files.exists(to.resolve(file.getFileName()))) {
                    Disk.move(file, to.resolve(file.getFileName()));
                }
            }
            if (list(from).isEmpty()) {
                Files.delete(from);
                LOGGER.info("[Hotwire] {} moved out of the game folder to {}", folder, to);
            }
        }
        return true;
    }

    private static void deleteGone(Path folders, Path apart) {
        for (Path folder : list(folders)) {
            Path where = folder.resolve(WHERE);
            try {
                if (!folder.equals(apart) && Files.isRegularFile(where)
                        && isLongUnused(Files.getLastModifiedTime(where).toInstant(), Instant.now())
                        && isGone(Path.of(Files.readString(where, StandardCharsets.UTF_8).strip()))) {
                    deleteTree(folder);
                }
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("[Hotwire] {} could not be cleared: {}", folder, e.toString());
            }
        }
    }

    static boolean isLongUnused(Instant lastStart, Instant now) {
        return lastStart.plus(UNUSED_FOR).isBefore(now);
    }

    private static boolean isGone(Path mods) {
        Path instance = mods.getParent();
        Path drive = mods.getRoot();
        return instance != null && drive != null && Files.isDirectory(drive) && !Files.exists(instance);
    }

    private static void deleteTree(Path folder) throws IOException {
        try (Stream<Path> walk = Files.walk(folder)) {
            for (Path path : walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static List<Path> list(Path folder) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    static String clean(String name) {
        String cleaned = name.replaceAll("[^A-Za-z0-9._ -]", "_").strip();
        return cleaned.isEmpty() ? "game" : cleaned.substring(0, Math.min(cleaned.length(), 40));
    }
}
