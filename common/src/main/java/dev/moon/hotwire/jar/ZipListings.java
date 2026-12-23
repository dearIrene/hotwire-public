package dev.moon.hotwire.jar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ZipListings {
    private static final int FEW = 1000;
    private static final long KEPT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final Map<ZipFile, Map<String, List<ZipEntry>>> BY_FOLDER = new ConcurrentHashMap<>();
    private static volatile long lastAsked;

    private ZipListings() {
    }

    public static Enumeration<? extends ZipEntry> list(ZipFile zip, String folder) {
        if (zip.size() < FEW) {
            return zip.entries();
        }
        lastAsked = System.nanoTime();
        return Collections.enumeration(BY_FOLDER.computeIfAbsent(zip, ZipListings::sort)
                .getOrDefault(findGroup(folder), List.of()));
    }

    public static void dropIdle() {
        if (!BY_FOLDER.isEmpty() && System.nanoTime() - lastAsked > KEPT_NANOS) {
            BY_FOLDER.clear();
        }
    }

    private static Map<String, List<ZipEntry>> sort(ZipFile zip) {
        Map<String, List<ZipEntry>> sorted = new HashMap<>();
        zip.stream().forEach(entry -> sorted.computeIfAbsent(findGroup(entry.getName()), group -> new ArrayList<>())
                .add(entry));
        return sorted;
    }

    private static String findGroup(String name) {
        int end = name.indexOf('/', name.indexOf('/') + 1);
        if (!name.startsWith("assets/") && !name.startsWith("data/") && end >= 0) {
            end = name.indexOf('/', end + 1);
        }
        return end < 0 ? name : name.substring(0, end);
    }
}
