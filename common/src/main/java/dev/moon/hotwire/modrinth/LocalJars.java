package dev.moon.hotwire.modrinth;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.config.Flags;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LocalJars {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalJars.class);
    private static final List<String> GAMES = List.of("", ".minecraft/", "minecraft/");

    private static final List<String> OWN_FOLDERS = List.of("hotwire/store", "hotwire/replaced", "hotwire/added",
            "hotwire/staging");

    private final @Nullable Path gameDir;
    private final List<Path> launcherHomes;

    public LocalJars(@Nullable Path gameDir, List<Path> launcherHomes) {
        this.gameDir = gameDir;
        this.launcherHomes = launcherHomes;
    }

    public static final LocalJars NONE = new LocalJars(null, List.of());

    public static List<Path> findLauncherHomes() {
        List<Path> out = new ArrayList<>();
        String home = System.getProperty("user.home");
        String appData = System.getenv("APPDATA");
        boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        Path data = Path.of(home, ".local", "share");
        if (appData != null) {
            data = Path.of(appData);
        } else if (mac) {
            data = Path.of(home, "Library", "Application Support");
        }
        out.add(data.resolve("ModrinthApp").resolve("profiles"));
        out.add(data.resolve("PrismLauncher").resolve("instances"));
        out.add(data.resolve("ATLauncher").resolve("instances"));
        out.add(Path.of(home, "curseforge", "minecraft", "Instances"));
        if (appData != null) {
            out.add(data.resolve(".minecraft"));
        } else {
            out.add(mac ? data.resolve("minecraft") : Path.of(home, ".minecraft"));
        }
        return out;
    }

    static boolean isSameJar(Path file, long size, String sha512) {
        try {
            return !Flags.NO_LOCAL_JARS && Files.isRegularFile(file)
                    && Files.size(file) == size && ModrinthClient.hashOf(file).equalsIgnoreCase(sha512);
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    public boolean copyTo(String fileName, long size, String sha512, Path part) {
        if (Flags.NO_LOCAL_JARS) {
            return false;
        }
        long began = System.nanoTime();
        List<Path> candidates = new ArrayList<>(this.findOfSize(size));
        candidates.sort(Comparator.comparing(file -> !file.getFileName().toString().startsWith(fileName)));
        Path copy = part.resolveSibling(part.getFileName() + ".local");
        try {
            for (Path file : candidates) {
                try {
                    Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
                    if (isSameJar(copy, size, sha512)) {
                        AtomicFiles.moveInto(copy, part);
                        LOGGER.info("[Hotwire] {} was read from {} in place of a download ({} ms)", fileName,
                                file.getParent(), (System.nanoTime() - began) / 1_000_000);
                        return true;
                    }
                } catch (IOException | UncheckedIOException e) {
                }
            }
            return false;
        } finally {
            try {
                Files.deleteIfExists(copy);
            } catch (IOException e) {
            }
        }
    }

    private List<Path> findOfSize(long size) {
        List<Path> out = new ArrayList<>();
        FileVisitor<Path> visitor = new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String name = file.getFileName().toString();
                if (attributes.size() == size && (name.endsWith(".jar") || name.endsWith(".jar.disabled"))) {
                    out.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        };
        for (Path folder : this.findModsFolders()) {
            try {
                Files.walkFileTree(folder, Set.of(), 1, visitor);
            } catch (IOException | UncheckedIOException e) {
            }
        }
        return out;
    }

    List<Path> findModsFolders() {
        Set<Path> homes = new LinkedHashSet<>();
        Path parent = this.gameDir == null ? null : this.gameDir.toAbsolutePath().getParent();
        if (parent != null) {
            homes.add(parent);
            if (parent.getParent() != null) {
                homes.add(parent.getParent());
            }
        }
        homes.addAll(this.launcherHomes);
        Set<Path> out = new LinkedHashSet<>();
        for (Path home : homes) {
            List<Path> instances = new ArrayList<>(isNearRoot(home) ? List.<Path>of() : list(home));
            instances.addFirst(home);
            for (Path instance : instances) {
                for (String game : GAMES) {
                    Path folder = instance.resolve(game + "mods");
                    if (Files.isDirectory(folder)) {
                        out.add(folder.normalize());
                    }
                    for (String own : OWN_FOLDERS) {
                        Path folderOfOwn = instance.resolve(game + own);
                        if (Files.isDirectory(folderOfOwn)) {
                            out.add(folderOfOwn.normalize());
                            list(folderOfOwn).stream().filter(Files::isDirectory)
                                    .forEach(one -> out.add(one.normalize()));
                        }
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    static boolean isNearRoot(Path home) {
        Path parent = home.toAbsolutePath().normalize().getParent();
        return parent == null || parent.getParent() == null;
    }

    private static List<Path> list(Path folder) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }
}
