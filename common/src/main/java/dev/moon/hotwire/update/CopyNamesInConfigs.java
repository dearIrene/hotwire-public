package dev.moon.hotwire.update;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CopyNamesInConfigs {
    private static final Logger LOGGER = LoggerFactory.getLogger(CopyNamesInConfigs.class);
    private static final byte[] MARK = "hotwire_live".getBytes(StandardCharsets.ISO_8859_1);

    static final Pattern PREFIX = Pattern.compile("hotwire_live([./])[A-Za-z0-9_$-]+\\1");

    private static final long LARGEST = 4L << 20;
    private static final int DEPTH = 6;

    private static final long SLACK_MILLIS = 10_000;
    private static final long NO_COPY = Long.MAX_VALUE;

    private CopyNamesInConfigs() {
    }

    public static List<Path> fixAfterCopies(Path liveCopies, List<Path> folders) {
        long first = findFirstCopy(liveCopies);
        return first == NO_COPY ? List.of() : fixUnder(folders, first - SLACK_MILLIS);
    }

    static long findFirstCopy(Path liveCopies) {
        if (!Files.isDirectory(liveCopies)) {
            return NO_COPY;
        }
        try (Stream<Path> files = Files.find(liveCopies, DEPTH, (path, attributes) -> attributes.isRegularFile())) {
            long first = NO_COPY;
            for (Path file : (Iterable<Path>) files::iterator) {
                first = Math.min(first, Files.getLastModifiedTime(file).toMillis());
            }
            return first;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {} could not be read; every settings file is looked through", liveCopies, e);
            return Long.MIN_VALUE + SLACK_MILLIS;
        }
    }

    static List<Path> fixUnder(List<Path> folders, long since) {
        List<Path> fixed = new ArrayList<>();
        for (Path folder : folders) {
            if (!Files.isDirectory(folder)) {
                continue;
            }
            try (Stream<Path> files = Files.find(folder, DEPTH, (path, attributes) -> isWrittenSince(attributes,
                    since))) {
                files.forEach(file -> {
                    if (fix(file)) {
                        fixed.add(file);
                    }
                });
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[Hotwire] {} could not be looked through for copies' names", folder, e);
            }
        }
        if (!fixed.isEmpty()) {
            LOGGER.warn("[Hotwire] settings files named a live copy's classes and were put back to the mods' own"
                    + " names: {}", fixed);
        }
        return fixed;
    }

    private static boolean isWrittenSince(BasicFileAttributes attributes, long since) {
        return attributes.isRegularFile() && attributes.lastModifiedTime().toMillis() >= since;
    }

    static boolean fix(Path file) {
        try {
            if (Files.size(file) > LARGEST) {
                return false;
            }
            byte[] bytes = Files.readAllBytes(file);
            if (!contains(bytes)) {
                return false;
            }
            String text = new String(bytes, StandardCharsets.ISO_8859_1);
            String fixedText = PREFIX.matcher(text).replaceAll("");
            if (fixedText.equals(text)) {
                return false;
            }
            AtomicFiles.write(file, fixedText.getBytes(StandardCharsets.ISO_8859_1));
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {} could not be looked through for copies' names", file, e);
            return false;
        }
    }

    private static boolean contains(byte[] bytes) {
        outer:
        for (int i = 0; i + MARK.length <= bytes.length; i++) {
            for (int j = 0; j < MARK.length; j++) {
                if (bytes[i + j] != MARK[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
