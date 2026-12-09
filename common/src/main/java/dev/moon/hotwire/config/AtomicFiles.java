package dev.moon.hotwire.config;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

public final class AtomicFiles {
    private AtomicFiles() {
    }

    public static void write(Path file, byte[] bytes) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path temp = Files.createTempFile(parent == null ? Path.of("") : parent, file.getFileName() + ".", ".tmp");
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            moveInto(temp, file);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static final int MOVE_TRIES = 5;
    private static final long MOVE_WAIT_MILLIS = 25;

    public static void moveInto(Path whole, Path file) throws IOException {
        synchronized (AtomicFiles.class) {
            retried(file, () -> {
                try {
                    Files.move(whole, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(whole, file, StandardCopyOption.REPLACE_EXISTING);
                }
            });
        }
    }

    public static void rename(Path file, Path renamed) throws IOException {
        retried(file, () -> Files.move(file, renamed));
    }

    private interface Move {
        void run() throws IOException;
    }

    private static void retried(Path file, Move move) throws IOException {
        for (int tries = 1; ; tries++) {
            try {
                move.run();
                return;
            } catch (FileSystemException e) {
                if (tries == MOVE_TRIES || e instanceof NoSuchFileException || e instanceof FileAlreadyExistsException) {
                    throw e;
                }
            }
            try {
                Thread.sleep(MOVE_WAIT_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted while " + file.getFileName() + " was held");
            }
        }
    }

    public static void writeString(Path file, String text) throws IOException {
        write(file, text.getBytes(StandardCharsets.UTF_8));
    }
}
