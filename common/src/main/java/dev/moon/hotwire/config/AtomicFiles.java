package dev.moon.hotwire.config;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AtomicFiles {
    private static final Logger LOGGER = LoggerFactory.getLogger(AtomicFiles.class);

    private AtomicFiles() {
    }

    public static void write(Path file, byte[] bytes) throws IOException {
        write(file, bytes, true);
    }

    public static void writeUnforced(Path file, String text) throws IOException {
        write(file, text.getBytes(StandardCharsets.UTF_8), false);
    }

    public static void writeUnforced(Path file, byte[] bytes) throws IOException {
        write(file, bytes, false);
    }

    private static void write(Path file, byte[] bytes, boolean force) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path temp = Files.createTempFile(parent == null ? Path.of("") : parent, file.getFileName() + ".", ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                out.write(bytes);
                if (force) {
                    out.getFD().sync();
                }
            }
            moveInto(temp, file);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static final int MOVE_TRIES = 7;
    private static final int DENIED_TRIES = 3;
    private static final long MOVE_WAIT_MILLIS = 25;

    public static void moveInto(Path whole, Path file) throws IOException {
        retried(file, () -> {
            synchronized (AtomicFiles.class) {
                try {
                    return Files.move(whole, file, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    return Files.move(whole, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        });
    }

    public static Path rename(Path file, Path renamed) throws IOException {
        return retried(file, () -> Files.move(file, renamed), true);
    }

    public static List<String> readAllLines(Path file) throws IOException {
        return retried(file, () -> Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    public static String readString(Path file) throws IOException {
        int[] tries = {0};
        return retried(file, () -> {
            try {
                return Files.readString(file);
            } catch (AccessDeniedException e) {
                if (++tries[0] == DENIED_TRIES) {
                    throw new IOException(e);
                }
                throw e;
            }
        });
    }

    public static void append(Path file, String text) throws IOException {
        retried(file, () -> Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND));
    }

    public static void copy(Path from, Path to) throws IOException {
        retried(to, () -> Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING));
    }

    public static boolean deleteIfExists(Path file) throws IOException {
        return retried(file, () -> Files.deleteIfExists(file));
    }

    public static void delete(Path file) throws IOException {
        retried(file, () -> {
            Files.delete(file);
            return file;
        });
    }

    private interface Move<T> {
        T run() throws IOException;
    }

    private static <T> T retried(Path file, Move<T> move) throws IOException {
        return retried(file, move, false);
    }

    private static <T> T retried(Path file, Move<T> move, boolean answered) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            for (int tries = 1; ; tries++) {
                try {
                    return move.run();
                } catch (FileSystemException e) {
                    if (e instanceof NoSuchFileException || e instanceof FileAlreadyExistsException) {
                        throw e;
                    }
                    if (tries == MOVE_TRIES) {
                        String kind = findKind(file);
                        String said = "[Hotwire] {} was held by another program through {} tries over {} ms ({}): a {}"
                                + " file";
                        Object[] told = {file.getFileName(), MOVE_TRIES,
                                MOVE_WAIT_MILLIS * ((1 << (MOVE_TRIES - 1)) - 1), e.getClass().getSimpleName(),
                                kind};

                        if (answered || kind.equals("jar")) {
                            LOGGER.info(said, told);
                        } else {
                            LOGGER.warn(said, told);
                        }
                        throw e;
                    }
                }
                try {
                    Thread.sleep(MOVE_WAIT_MILLIS << (tries - 1));
                } catch (InterruptedException e) {
                    interrupted = true;
                    throw new InterruptedIOException("interrupted while " + file.getFileName() + " was held");
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static String findKind(Path file) {
        String path = file.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (path.endsWith(".jar") || path.contains(".jar.")) {
            return "jar";
        }
        if (path.contains("/hotwire/")) {
            return path.contains("/config/") ? "config" : "state";
        }
        return path.contains("/config/") || path.endsWith("options.txt") ? "config" : "game";
    }

    public static void writeString(Path file, String text) throws IOException {
        write(file, text.getBytes(StandardCharsets.UTF_8));
    }
}
