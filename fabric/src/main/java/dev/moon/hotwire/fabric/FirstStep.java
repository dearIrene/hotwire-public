package dev.moon.hotwire.fabric;

import dev.moon.hotwire.jar.DamagedJars;
import java.io.IOException;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.gui.FabricGuiEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FirstStep implements LanguageAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(FirstStep.class);

    public FirstStep() {
        try {
            EarlyPart.addPart();
        } catch (NoClassDefFoundError e) {
            endForDamagedJars(e);
            throw e;
        }
    }

    private static void endForDamagedJars(NoClassDefFoundError missing) {
        List<String> deleted;
        try {
            deleted = DamagedJars.deleteFrom(FabricLoader.getInstance().getGameDir().resolve(".fabric")
                    .resolve("processedMods"));
        } catch (IOException | RuntimeException e) {
            missing.addSuppressed(e);
            return;
        }
        if (deleted.isEmpty()) {
            return;
        }
        String what = "Start the game again: files Fabric Loader had unpacked were damaged, and are deleted now. It"
                + " makes them anew at the next start.";
        String why = "This can happen when the PC crashes or loses power as they are written. No mod is at fault: "
                + String.join(", ", deleted);
        LOGGER.error("[Hotwire] {} {}", what, why);
        FabricGuiEntry.displayError(what, new IOException(why), true);
    }

    @Override
    public <T> T create(ModContainer mod, String value, Class<T> type) throws LanguageAdapterException {
        throw new LanguageAdapterException("Hotwire's part adapter makes no entrypoints: " + value);
    }
}
