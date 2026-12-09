package dev.moon.hotwire.add;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SqlDrivers {
    private static final Logger LOGGER = LoggerFactory.getLogger(SqlDrivers.class);
    private static final String LIST = "META-INF/services/java.sql.Driver";

    private SqlDrivers() {
    }

    static List<String> read(Path jar) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry list = zip.getEntry(LIST);
            if (list == null) {
                return names;
            }
            try (InputStream in = zip.getInputStream(list);
                    BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                    int note = line.indexOf('#');
                    String name = (note < 0 ? line : line.substring(0, note)).strip();
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }

    public static void start(Path jar, ClassLoader loader) {
        try {
            for (String name : read(jar)) {
                try {
                    Class.forName(name, true, loader);
                    LOGGER.info("[Hotwire] the added {} brings the database driver {}, started for it",
                            jar.getFileName(), name);
                } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                    LOGGER.info("[Hotwire] the database driver {} of the added {} did not start: {}", name,
                            jar.getFileName(), e.toString());
                }
            }
        } catch (IOException e) {
            LOGGER.info("[Hotwire] the added {} could not be read for database drivers: {}", jar.getFileName(),
                    e.toString());
        }
    }
}
