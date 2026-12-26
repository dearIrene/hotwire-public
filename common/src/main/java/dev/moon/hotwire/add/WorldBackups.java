package dev.moon.hotwire.add;

import dev.moon.hotwire.config.Disk;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class WorldBackups {
    private static final long FULL_BELOW = 64L << 20;
    private static final AtomicReference<String> NOT_REOPENED = new AtomicReference<>("");

    private static final long LEFT_OVER = 512L * 1024 * 1024;

    private static final Set<String> GAME_FOLDERS = Set.of("region", "entities", "poi", "data", "playerdata", "stats",
            "advancements", "datapacks", "dimensions", "DIM1", "DIM-1");
    private static final Pattern GAME_FILE = Pattern.compile("[rc]\\.-?\\d+\\.-?\\d+\\.mc[ac]"
            + "|(?:level|session|uid|idcounts|raids|raids_end|scoreboard|random_sequences|chunks|map_\\d+)"
            + "(?:\\.[a-z_]+)+");
    private static final Pattern EXTENSION = Pattern.compile("\\.[a-z0-9_]{1,8}$");
    private static final Pattern SLASH = Pattern.compile("/");

    private WorldBackups() {
    }

    public static void noteNotReopened(String why) {
        NOT_REOPENED.set(why);
    }

    public static String takeNotReopened() {
        return NOT_REOPENED.getAndSet("");
    }

    public static String findUnread(String level, Throwable thrown) {
        String said = String.valueOf(thrown.getMessage());

        int reason = said.lastIndexOf(" (");
        if (reason >= 0 && (said.indexOf('/', reason) >= 0 || said.indexOf('\\', reason) >= 0)) {
            reason = -1;
        }
        String file = (reason < 0 ? said : said.substring(0, reason)).replace('\\', '/');
        int inside = file.lastIndexOf("/" + level + "/");
        if (inside < 0) {
            return "a file";
        }
        String[] names = SLASH.split(file.substring(inside + level.length() + 2), -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < names.length - 1; i++) {
            String folder = GAME_FOLDERS.contains(names[i]) ? names[i] : "…";
            if (!folder.equals("…") || !out.toString().endsWith("…/")) {
                out.append(folder).append('/');
            }
        }
        String name = names[names.length - 1];
        Matcher extension = EXTENSION.matcher(name);
        return out + (GAME_FILE.matcher(name).matches() ? name : "…" + (extension.find() ? extension.group() : ""));
    }

    public static long findRoomNeeded(long size) {
        return size + Math.max(size / 10, LEFT_OVER);
    }

    public static long findSize(Path world) throws IOException {
        try (Stream<Path> files = Files.walk(world)) {
            return files.filter(Files::isRegularFile).mapToLong(WorldBackups::findFileSize).sum();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static long findFileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    public static long findFreeSpace(Path backups) throws IOException {
        @Nullable Path at = backups.toAbsolutePath();
        while (at != null && !Files.exists(at)) {
            at = at.getParent();
        }
        if (at == null) {
            throw new IOException("no folder above " + backups + " is there");
        }
        return Files.getFileStore(at).getUsableSpace();
    }

    public static boolean isFull(Path backups) {
        return isFull(backups, FULL_BELOW);
    }

    static boolean isFull(Path backups, long below) {
        try {
            return findFreeSpace(backups) < below;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static Set<Path> list(Path backups) throws IOException {
        if (!Files.isDirectory(backups)) {
            return Set.of();
        }
        try (Stream<Path> files = Files.list(backups)) {
            return files.collect(Collectors.toSet());
        }
    }

    public record Copies(Path folder, int count, long bytes) {
    }

    public static Copies findCopies(Path backups, String level) {
        int count = 0;
        long bytes = 0;
        try {
            for (Path file : list(backups)) {
                String name = file.getFileName().toString();
                if (isBackupOf(name, level)) {
                    count++;
                    bytes += findFileSize(file);
                }
            }
        } catch (IOException e) {
            return new Copies(backups, 0, 0);
        }
        return new Copies(backups, count, bytes);
    }

    static boolean isBackupOf(String name, String level) {
        return name.endsWith(".zip")
                && (name.contains("_" + level) || name.contains("_" + level.replaceAll("[./\"]", "_")));
    }

    public static List<Path> deleteNewZips(Path backups, Set<Path> before, String level) throws IOException {
        List<Path> deleted = new ArrayList<>();
        for (Path file : list(backups)) {
            String name = file.getFileName().toString();
            if (!before.contains(file) && isBackupOf(name, level)) {
                Disk.delete(file);
                deleted.add(file);
            }
        }
        return deleted;
    }
}
