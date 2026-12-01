package dev.moon.hotwire.add;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;

public final class NativeLibraries {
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
