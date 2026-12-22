package dev.moon.hotwire.fabric;

import dev.moon.hotwire.report.Causes;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class CoreShaderPacks {
    private static final Logger LOGGER = LoggerFactory.getLogger(CoreShaderPacks.class);

    private static final String NOT_MADE = "Failed to load required shader programs";

    private static final String CHOSEN = "file/";

    private CoreShaderPacks() {
    }

    static List<String> findBehind(Throwable failure) {
        String said = Causes.findInnermost(failure).getMessage();
        if (said == null || !said.startsWith(NOT_MADE)) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        Minecraft.getInstance().getResourceManager().listPacks()
                .filter(pack -> pack.packId().startsWith(CHOSEN) && hasShaders(pack))
                .forEach(pack -> found.add(pack.packId()));
        return found;
    }

    private static boolean hasShaders(PackResources pack) {
        boolean[] any = new boolean[1];
        try {
            pack.listResources(PackType.CLIENT_RESOURCES, "minecraft", "shaders", (id, file) -> any[0] = true);
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] {} could not be looked through for shaders: {}", pack.packId(), e.toString());
        }
        return any[0];
    }
}
