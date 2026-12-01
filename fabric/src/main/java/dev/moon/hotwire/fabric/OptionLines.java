package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OptionLines {
    private static final Logger LOGGER = LoggerFactory.getLogger(OptionLines.class);

    private OptionLines() {
    }

    public static Map<String, String> read() {
        Map<String, String> lines = new LinkedHashMap<>();
        Path file = findFile();
        if (!Files.isRegularFile(file)) {
            return lines;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    lines.putIfAbsent(line.substring(0, colon), line);
                }
            }
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] options.txt could not be read before a save: {}", e.toString());
        }
        return lines;
    }

    public static void restoreUnwritten(Map<String, String> before) {
        if (before.isEmpty()) {
            return;
        }
        Map<String, String> written = read();
        List<String> left = new ArrayList<>();
        before.forEach((name, line) -> {
            if (!written.containsKey(name)) {
                left.add(line);
            }
        });
        if (left.isEmpty() || written.isEmpty()) {
            return;
        }
        try {
            List<String> all = new ArrayList<>(Files.readAllLines(findFile(), StandardCharsets.UTF_8));
            all.addAll(left);

            AtomicFiles.writeString(findFile(), String.join(System.lineSeparator(), all) + System.lineSeparator());
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} lines of options.txt could not be put back: {}", left.size(), e.toString());
        }
    }

    private static Path findFile() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("options.txt");
    }
}
