package dev.moon.hotwire.jar;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

public final class DamagedJars {
    private DamagedJars() {
    }

    public static List<String> deleteFrom(Path folder) throws IOException {
        List<String> deleted = new ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return deleted;
        }
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(folder, "*.jar")) {
            for (Path jar : jars) {
                if (isDamaged(jar)) {
                    Files.deleteIfExists(jar);
                    deleted.add(jar.getFileName().toString());
                }
            }
        }
        return deleted;
    }

    private static boolean isDamaged(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.size() == 0;
        } catch (ZipException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
