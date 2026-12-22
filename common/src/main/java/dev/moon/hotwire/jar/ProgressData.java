package dev.moon.hotwire.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public final class ProgressData {
    private static final Set<String> KINDS = Set.of("advancement", "advancements", "recipe", "recipes");

    private static final int MAX_DEPTH = 4;

    private static final Map<Path, Scan> SCANS = new ConcurrentHashMap<>();

    private record Scan(long size, FileTime modified, Set<String> namespaces) {
    }

    private ProgressData() {
    }

    public static Set<String> findNamespaces(Path jar) {
        try {
            BasicFileAttributes now = Files.readAttributes(jar, BasicFileAttributes.class);
            Scan last = SCANS.get(jar);
            if (last == null || last.size() != now.size() || !last.modified().equals(now.lastModifiedTime())) {
                last = new Scan(now.size(), now.lastModifiedTime(), scan(jar));
                SCANS.put(jar, last);
            }
            return last.namespaces();
        } catch (IOException | RuntimeException e) {
            return Set.of();
        }
    }

    private static Set<String> scan(Path jar) throws IOException {
        Set<String> found = new HashSet<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (!note(entry.getName(), found) && entry.getName().endsWith(".jar")) {
                    try (ZipInputStream inner = new ZipInputStream(zip.getInputStream(entry))) {
                        read(inner, found, 1);
                    }
                }
            }
        }
        return Set.copyOf(found);
    }

    private static boolean note(String name, Set<String> found) {
        String[] parts = name.split("/", 4);
        boolean data = parts.length == 4 && parts[0].equals("data") && KINDS.contains(parts[2]);
        if (data) {
            found.add(parts[1]);
        }
        return data;
    }

    private static void read(ZipInputStream zip, Set<String> found, int depth) throws IOException {
        for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
            if (!note(entry.getName(), found) && entry.getName().endsWith(".jar") && depth < MAX_DEPTH) {
                read(new ZipInputStream(zip), found, depth + 1);
            }
        }
    }
}
