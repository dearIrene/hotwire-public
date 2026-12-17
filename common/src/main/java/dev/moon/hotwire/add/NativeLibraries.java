package dev.moon.hotwire.add;

import dev.moon.hotwire.telemetry.Telemetry;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NativeLibraries {
    private static final Logger LOGGER = LoggerFactory.getLogger(NativeLibraries.class);

    private NativeLibraries() {
    }

    static boolean hasOneForThisSystem(Path jar) {
        return hasOneFor(jar, System.getProperty("os.name", ""));
    }

    static boolean hasOneFor(Path jar, String osName) {
        List<String> endings = findEndings(osName);
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.stream().anyMatch(entry -> {
                String name = entry.getName().toLowerCase(Locale.ROOT);
                return !entry.isDirectory() && endings.stream().anyMatch(name::endsWith);
            });
        } catch (IOException e) {
            return false;
        }
    }

    static void tellFound(Path jar, ClassLoader game) {
        List<String> endings = findEndings(System.getProperty("os.name", ""));
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            List<String> natives = zip.stream().filter(entry -> !entry.isDirectory()).map(ZipEntry::getName)
                    .filter(name -> endings.stream().anyMatch(name.toLowerCase(Locale.ROOT)::endsWith)).toList();
            if (!natives.isEmpty()) {
                long found = natives.stream().map(game::getResource).filter(Objects::nonNull).count();
                LOGGER.info("[Hotwire] {} carries {} native files for this system; the game's loader finds {} of"
                        + " them", jar.getFileName().toString(), natives.size(), found);

                Telemetry.noteNatives(jar.getFileName() + ": " + natives.size() + " native files for this system, "
                        + found + " found by the game's loader, on " + System.getProperty("os.arch", "?"));
            }
        } catch (IOException e) {
        }
    }

    public static boolean isForThisSystem(String path) {
        String name = path.toLowerCase(Locale.ROOT);
        return findEndings(System.getProperty("os.name", "")).stream().anyMatch(name::endsWith);
    }

    private static List<String> findEndings(String osName) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return List.of(".dll");
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return List.of(".dylib", ".jnilib");
        }
        return List.of(".so");
    }
}
