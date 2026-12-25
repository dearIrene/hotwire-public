package dev.moon.hotwire.jar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class ProgressData {
    private static final Set<String> KINDS = Set.of("advancement", "advancements", "recipe", "recipes");

    private static final Map<Path, Scan> SCANS = new ConcurrentHashMap<>();

    private record Scan(long size, FileTime modified, Set<String> namespaces) {
    }

    private ProgressData() {
    }

    public static Set<String> findNamespaces(Path jar) throws IOException {
        BasicFileAttributes now = Files.readAttributes(jar, BasicFileAttributes.class);
        Scan last = SCANS.get(jar);
        if (last == null || last.size() != now.size() || !last.modified().equals(now.lastModifiedTime())) {
            last = new Scan(now.size(), now.lastModifiedTime(), scan(jar));
            SCANS.put(jar, last);
        }
        return last.namespaces();
    }

    private static Set<String> scan(Path jar) throws IOException {
        Set<String> found = new HashSet<>();
        JarWalk.walk(jar, (name, depth) -> name.endsWith(".jar"), new ZipBudget(), (name, depth, bytes) -> {
            String[] parts = name.split("/", 4);
            if (parts.length == 4 && parts[0].equals("data") && KINDS.contains(parts[2])) {
                found.add(parts[1]);
            }
            return false;
        });
        return Set.copyOf(found);
    }
}
