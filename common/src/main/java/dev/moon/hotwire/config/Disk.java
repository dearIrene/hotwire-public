package dev.moon.hotwire.config;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import org.jspecify.annotations.Nullable;

public final class Disk {
    enum Kind { WRITE, APPEND, REPLACE, RENAME, COPY, LINK, DELETE }

    interface Watch {
        void onChange(Kind kind, Path file, @Nullable Path from, byte @Nullable [] bytes) throws IOException;
    }

    static final String PART = ".part";
    static volatile @Nullable Watch watch;

    private Disk() {
    }

    private static void ask(Kind kind, Path file, @Nullable Path from, byte @Nullable [] bytes) throws IOException {
        Watch asked = watch;
        if (asked != null) {
            asked.onChange(kind, file, from, bytes);
        }
    }

    static void write(Path file, byte[] bytes, boolean force) throws IOException {
        ask(Kind.WRITE, file, null, bytes);
        try (FileOutputStream out = new FileOutputStream(file.toFile())) {
            out.write(bytes);

            if (force && watch == null) {
                out.getFD().sync();
            }
        }
    }

    static Path append(Path file, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ask(Kind.APPEND, file, null, bytes);
        return Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public static void replace(Path from, Path to) throws IOException {
        ask(Kind.REPLACE, to, from, null);
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void move(Path from, Path to) throws IOException {
        try {
            replace(from, to);
        } catch (AtomicMoveNotSupportedException otherDisk) {
            copy(from, to);
            try {
                delete(from);
            } finally {
                if (Files.exists(from)) {
                    delete(to);
                }
            }
            if (Files.exists(from)) {
                throw new FileSystemException(from.toString(), to.toString(), "it stayed after its move");
            }
        }
    }

    public static Path rename(Path file, Path renamed) throws IOException {
        ask(Kind.RENAME, renamed, file, null);
        return Files.move(file, renamed);
    }

    public static Path copy(Path from, Path to) throws IOException {
        Path part = to.resolveSibling(to.getFileName() + PART);
        ask(Kind.COPY, part, from, null);
        try {
            Files.copy(from, part, StandardCopyOption.REPLACE_EXISTING);
            try {
                replace(part, to);
            } catch (AtomicMoveNotSupportedException neverHere) {
                Files.move(part, to, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            delete(part);
            throw e;
        }
        return to;
    }

    public static void link(Path file, Path as) throws IOException {
        delete(as);
        try {
            ask(Kind.LINK, as, file, null);
            Files.createLink(as, file);
        } catch (IOException | UnsupportedOperationException noLinks) {
            copy(file, as);
        }
    }

    public static boolean delete(Path file) throws IOException {
        if (Files.notExists(file)) {
            return false;
        }
        ask(Kind.DELETE, file, null, null);
        return Files.deleteIfExists(file);
    }
}
