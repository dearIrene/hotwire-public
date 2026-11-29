package dev.moon.hotwire.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

public interface JarProcessor {
    Optional<Path> process(Path jar) throws IOException;
}
