package dev.moon.hotwire.jar;

import java.nio.file.Path;
import java.util.List;
import net.fabricmc.loader.api.ModContainer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModRoots {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModRoots.class);

    private ModRoots() {
    }

    public static List<Path> of(ModContainer mod) {
        try {
            return mod.getRootPaths();
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] the files of {} cannot be opened, and are left out: {}", mod.getMetadata().getId(),
                    e.toString());
            return List.of();
        }
    }
}
