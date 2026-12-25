package dev.moon.hotwire.engine;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.rebuild.KnotInternals;
import dev.moon.hotwire.report.GameLog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

public final class DisabledJars {
    public static final String SUFFIX = ".disabled";

    private DisabledJars() {
    }

    public static Path disable(Path jar, boolean runs) throws IOException {
        if (String.valueOf(jar.getFileName()).endsWith(SUFFIX)) {
            return jar;
        }
        Path disabled = jar.resolveSibling(jar.getFileName() + SUFFIX);
        makeRoom(jar, disabled);
        if (runs) {
            KnotInternals.renameOnClassPath(jar, disabled);
            return disabled;
        }
        KnotInternals.dropFromClassPath(jar);

        if (Files.notExists(jar) && Files.isRegularFile(disabled)) {
            return disabled;
        }
        try {
            AtomicFiles.rename(jar, disabled);
        } catch (IOException e) {
            throw new IOException(e.getMessage() + " (" + KnotInternals.describeOpenZips(jar) + ")", e);
        }
        return disabled;
    }

    static void makeRoom(Path jar, Path disabled) throws IOException {
        if (!Files.exists(disabled) || Files.notExists(jar)) {
            return;
        }
        if (Files.mismatch(jar, disabled) == -1) {
            AtomicFiles.delete(disabled);
            return;
        }
        GameLog.LOGGER.info("[Hotwire] {} was beside {} and went to {}", disabled.getFileName(), jar.getFileName(),
                JarBin.throwAway(disabled));
    }

    public static @Nullable Path findNow(Path jar) {
        if (Files.exists(jar)) {
            return jar;
        }
        String name = String.valueOf(jar.getFileName());
        Path other = jar.resolveSibling(name.endsWith(SUFFIX) ? name.substring(0, name.length() - SUFFIX.length())
                : name + SUFFIX);
        return Files.exists(other) ? other : null;
    }

    public static Path rename(Path disabled) throws IOException {
        return restore(disabled, false, () -> { });
    }

    public static Path renameBack(Path jar) throws IOException {
        KnotInternals.dropFromClassPath(jar);
        Path disabled = jar.resolveSibling(jar.getFileName() + SUFFIX);
        if (Files.notExists(jar) && Files.isRegularFile(disabled)) {
            return disabled;
        }
        return AtomicFiles.rename(jar, disabled);
    }

    public static Path restore(Path given, boolean runs, Runnable classPathChanged) throws IOException {
        String name = String.valueOf(given.getFileName());
        boolean isOff = name.endsWith(SUFFIX);
        Path jar = isOff ? given.resolveSibling(name.substring(0, name.length() - SUFFIX.length())) : given;
        Path disabled = isOff ? given : given.resolveSibling(name + SUFFIX);
        if (!runs) {
            if (Files.notExists(disabled) && Files.isRegularFile(jar)) {
                return jar;
            }

            KnotInternals.dropFromClassPath(disabled);

            if (Files.isRegularFile(jar) && Files.isRegularFile(disabled) && Files.mismatch(jar, disabled) == -1) {
                AtomicFiles.delete(disabled);
                return jar;
            }
            return AtomicFiles.rename(disabled, jar);
        }
        KnotInternals.renameOnClassPath(disabled, jar);
        classPathChanged.run();
        return jar;
    }
}
