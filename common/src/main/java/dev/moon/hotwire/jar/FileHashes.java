package dev.moon.hotwire.jar;

import dev.moon.hotwire.config.AtomicFiles;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FileHashes {
    private static final Logger LOGGER = LoggerFactory.getLogger(FileHashes.class);
    private static final String HEADING = "hotwire file hashes 1";

    private static final Set<String> NAMING = Set.of("SHA-512", "SHA-1");

    private record Stamp(String algorithm, Path path, long size, long changed, long made) {
    }

    private record HashEntry(String hash, boolean stored) {
    }

    private static final Map<Stamp, HashEntry> KNOWN = new ConcurrentHashMap<>();
    private static volatile @Nullable Path storedIn;
    private static volatile boolean storedRead;
    private static volatile boolean storedChanged;

    private FileHashes() {
    }

    public static void storeIn(Path file) {
        synchronized (KNOWN) {
            KNOWN.values().removeIf(HashEntry::stored);
            storedRead = false;
            storedChanged = false;
            storedIn = file;
        }
    }

    public static String findSha256(Path file) throws IOException {
        return hash("SHA-256", file, false);
    }

    public static String findSha512(Path file) throws IOException {
        return hash("SHA-512", file, false);
    }

    public static String findSha1(Path file) throws IOException {
        return hash("SHA-1", file, true);
    }

    public static @Nullable String findHashedSha1(Path file) {
        try {
            readStored();
            HashEntry known = KNOWN.get(stampOf("SHA-1", file));
            return known == null ? null : known.hash();
        } catch (IOException e) {
            return null;
        }
    }

    public static Map<String, String> findSha512ByName(Map<String, Path> files) {
        Map<String, String> out = new LinkedHashMap<>();
        files.forEach((name, file) -> {
            try {
                out.put(name, hash("SHA-512", file, true));
            } catch (IOException e) {
                LOGGER.info("[Hotwire] {} could not be hashed: {}", file.getFileName(), e.toString());
            }
        });
        saveStored();
        return out;
    }

    public static void saveStored() {
        Path file = storedIn;
        if (file == null || !storedChanged) {
            return;
        }
        synchronized (KNOWN) {
            storedChanged = false;
            StringBuilder out = new StringBuilder(HEADING).append('\n');
            KNOWN.forEach((stamp, known) -> {
                try {
                    if (NAMING.contains(stamp.algorithm()) && stampOf(stamp.algorithm(), stamp.path()).equals(stamp)) {
                        out.append(stamp.algorithm()).append('\t').append(stamp.size()).append('\t')
                                .append(stamp.changed()).append('\t').append(stamp.made()).append('\t')
                                .append(known.hash()).append('\t').append(stamp.path()).append('\n');
                    }
                } catch (IOException e) {
                }
            });
            try {
                AtomicFiles.writeString(file, out.toString());
            } catch (IOException e) {
                LOGGER.info("[Hotwire] the jars' hashes could not be stored: {}", e.toString());
            }
        }
    }

    private static void readStored() {
        Path file = storedIn;
        if (file == null || storedRead) {
            return;
        }
        synchronized (KNOWN) {
            if (storedRead) {
                return;
            }
            storedRead = true;
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return;
            }
            if (lines.isEmpty() || !lines.get(0).equals(HEADING)) {
                return;
            }
            for (String line : lines.subList(1, lines.size())) {
                String[] parts = line.split("\t", 6);
                try {
                    if (parts.length == 6 && NAMING.contains(parts[0])) {
                        KNOWN.putIfAbsent(new Stamp(parts[0], Path.of(parts[5]), Long.parseLong(parts[1]),
                                Long.parseLong(parts[2]), Long.parseLong(parts[3])), new HashEntry(parts[4], true));
                    }
                } catch (RuntimeException e) {
                }
            }
        }
    }

    private static Stamp stampOf(String algorithm, Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        return new Stamp(algorithm, file.toAbsolutePath().normalize(), attributes.size(),
                attributes.lastModifiedTime().toMillis(), attributes.creationTime().toMillis());
    }

    private static String hash(String algorithm, Path file, boolean naming) throws IOException {
        if (naming) {
            readStored();
        }
        Stamp stamp = stampOf(algorithm, file);
        HashEntry known = KNOWN.get(stamp);
        if (known != null && (naming || !known.stored())) {
            return known.hash();
        }
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            byte[] buffer = new byte[1 << 16];
            for (int read = in.read(buffer); read > 0; read = in.read(buffer)) {
                digest.update(buffer, 0, read);
            }
            String made = HexFormat.of().formatHex(digest.digest());
            KNOWN.put(stamp, new HashEntry(made, false));
            if (NAMING.contains(algorithm) && storedIn != null) {
                storedChanged = true;
            }
            return made;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " is missing from this JVM", e);
        }
    }
}
