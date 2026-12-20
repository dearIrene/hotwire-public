package dev.moon.hotwire.fabric;

import dev.moon.hotwire.engine.AntiCrashOffer;
import dev.moon.hotwire.engine.CrashNotice;
import dev.moon.hotwire.engine.EngineApi;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.report.CrashedStarts;
import dev.moon.hotwire.report.StartWatch;
import java.util.Arrays;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FirstMenu {
    private static final Logger LOGGER = LoggerFactory.getLogger(FirstMenu.class);
    private static final boolean QUICK_PLAY = Arrays.stream(FabricLoader.getInstance().getLaunchArguments(true))
            .anyMatch(argument -> argument.startsWith("--quickPlay"));
    private static volatile boolean done;

    private static boolean sawWorld;
    private static boolean wentWell;

    private FirstMenu() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static void check() {
        if (done) {
            return;
        }

        if (!wentWell && StartLoadCheck.isLoaded()) {
            wentWell = true;
            CrashedStarts.reachMenu();
        }
        Minecraft game = Minecraft.getInstance();
        if (game.level != null || game.getSingleplayerServer() != null) {
            sawWorld = true;
            return;
        }
        Screen open = Spellings.openScreen();
        if (open == null || (QUICK_PLAY && !sawWorld) || !StartLoadCheck.isLoaded()
                || EngineApi.findEngine() == null) {
            return;
        }
        done = true;
        LOGGER.info("[Hotwire] the start's first menu: {}", open.getClass().getName());
        StartWatch.reachMenu();
        HotwireClient.onTitleScreen();
        CrashNotice.showIfDue();
        UrgentNotice.showIfDue();

        if (Spellings.openScreen() == open) {
            AntiCrashOffer.showIfDue();
        }
    }
}
