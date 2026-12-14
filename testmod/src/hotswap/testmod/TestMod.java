package hotswap.testmod;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.util.Date;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * A tiny test mod, compiled against the REAL Forge 1.20.1 API.
 *
 * It does only what a "simplest possible" mod does: it listens to Forge's common setup event
 * and leaves proof that it ran. It is the payload we will later load into a running game
 * without a restart, so we first check that it works as a normal mod.
 *
 * Proof it ran:
 *   1. a line starting with [HotswapTest] in the game console / latest.log
 *   2. the file hotswaptest-ran.txt in the game folder (one line is added per run)
 */
@Mod("hotswaptest")
public class TestMod {

    public TestMod() {
        // Lets you join servers that do not have this mod.
        ModLoadingContext.get().registerDisplayTest(IExtensionPoint.DisplayTest.IGNORE_ALL_VERSION);

        // The mod event bus is where Forge posts lifecycle events like "common setup".
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(this::onCommonSetup);
        System.out.println("[HotswapTest] Mod constructed.");
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        System.out.println("[HotswapTest] Common setup event received. The test mod works.");
        try (Writer w = new FileWriter(new File("hotswaptest-ran.txt"), true)) {
            w.write("hotswaptest ran at " + new Date() + System.lineSeparator());
        } catch (IOException e) {
            System.out.println("[HotswapTest] Could not write hotswaptest-ran.txt: " + e);
        }
    }
}
