package hotswap.mod;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Map;

import hotswap.agent.HotswapAgent;

/**
 * Loads a live-loaded mod's config files. Forge does this at startup, which a live load skips,
 * so the mod's settings would otherwise be empty when its handlers read them.
 */
final class LiveConfig {

    private LiveConfig() {
    }

    static void load(Object container, ClassLoader loader) {
        try {
            String modId = (String) container.getClass().getMethod("getModId").invoke(container);
            Class<?> trackerC = Class.forName("net.minecraftforge.fml.config.ConfigTracker", true, loader);
            Class<?> configC = Class.forName("net.minecraftforge.fml.config.ModConfig", true, loader);
            Object tracker = trackerC.getField("INSTANCE").get(null);
            Object dirHolder = Class.forName("net.minecraftforge.fml.loading.FMLPaths", true, loader)
                    .getField("CONFIGDIR").get(null);
            Path dir = (Path) dirHolder.getClass().getMethod("get").invoke(dirHolder);

            Method open = trackerC.getDeclaredMethod("openConfig", configC, Path.class);
            open.setAccessible(true);

            @SuppressWarnings("unchecked")
            Map<String, Object> files = (Map<String, Object>) trackerC.getMethod("fileMap").invoke(tracker);
            int count = 0;
            for (Object cfg : files.values()) {
                if (!modId.equals(configC.getMethod("getModId").invoke(cfg))) {
                    continue;
                }
                open.invoke(tracker, cfg, dir);
                count++;
                HotswapAgent.log("Live config: loaded " + configC.getMethod("getFileName").invoke(cfg) + " for '" + modId + "'.");
            }
            if (count == 0) {
                HotswapAgent.log("Live config: '" + modId + "' has no config files.");
            }
        } catch (Throwable t) {
            HotswapAgent.log("Live config: could not load config files: " + t);
        }
    }
}
