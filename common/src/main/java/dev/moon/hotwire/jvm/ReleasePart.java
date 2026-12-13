package dev.moon.hotwire.jvm;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

public final class ReleasePart {
    private static volatile @Nullable Path path;

    private ReleasePart() {
    }

    public static void setPath(Path jar) {
        path = jar;
    }

    public static @Nullable Path findPath() {
        return path;
    }
}
