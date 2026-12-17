package dev.moon.hotwire.add;

import dev.moon.hotwire.jar.ModManifest;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class NewerJava {
    private static final Pattern LEVEL = Pattern.compile("\"compatibilityLevel\"\\s*:\\s*\"JAVA_(\\d+)\"");

    private static final int MAJOR_OFFSET = 44;

    private static final Set<String> LOADED_AT_LAUNCH = Set.of("main", "client", "preLaunch");

    private NewerJava() {
    }

    static int find(Path file, ModManifest manifest, int running) {
        int needed = 0;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (ModManifest.MixinConfigRef config : manifest.mixinConfigs()) {
                ZipEntry entry = zip.getEntry(config.config());
                if (entry != null) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        Matcher level = LEVEL.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        if (level.find()) {
                            needed = Math.max(needed, Integer.parseInt(level.group(1)));
                        }
                    }
                }
            }

            for (Map.Entry<String, List<ModManifest.Entrypoint>> points : manifest.entrypoints().entrySet()) {
                if (!LOADED_AT_LAUNCH.contains(points.getKey())) {
                    continue;
                }
                for (ModManifest.Entrypoint point : points.getValue()) {
                    String type = point.value().split("::", 2)[0].replace('.', '/');
                    ZipEntry entry = zip.getEntry(type + ".class");
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            byte[] head = in.readNBytes(8);
                            if (head.length == 8) {
                                needed = Math.max(needed, ((head[6] & 0xFF) << 8 | (head[7] & 0xFF)) - MAJOR_OFFSET);
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return 0;
        }
        return needed > running ? needed : 0;
    }
}
