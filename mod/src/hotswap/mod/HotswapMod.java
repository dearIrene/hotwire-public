package hotswap.mod;

import java.util.function.Supplier;

import hotswap.agent.HotswapAgent;
import net.minecraftforge.fml.common.Mod;

/**
 * The Forge mod entry point. Forge finds this class through the @Mod annotation and creates
 * it while the game is loading mods.
 *
 * It does three things, and none can break the game (every error is caught):
 *   1. Tells Forge that servers do not need this mod (display test, see below).
 *   2. Registers the "!mr" chat commands (search and download from Modrinth).
 *   3. Starts the self-hook on a background thread.
 *
 * It uses no Forge or Minecraft class directly: the Forge call is made through reflection, so
 * the same class loads on any Forge version and compiles without Forge's jars.
 */
@Mod("hotswap")
public class HotswapMod {

    public HotswapMod() {
        registerDisplayTest();
        MenuKey.register();
        ClientCommands.register();
        // Live loads happen only on command (/hotswap load <jar>), never automatically at startup.
        try {
            Thread thread = new Thread(SelfHook::run, "Hotswap-Bootstrap");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable t) {
            System.out.println("[Hotswap] Could not start the hook thread: " + t);
        }
    }

    /**
     * Without this, Forge 1.20.1 refuses to let you join a server that does not have the same
     * mod. It is the same as writing, in Forge's own API:
     *
     *   ModLoadingContext.get().registerDisplayTest(IExtensionPoint.DisplayTest.IGNORE_ALL_VERSION);
     *
     * It has to run right here in the constructor, on the thread Forge constructs the mod on,
     * because Forge remembers "the mod being loaded" per thread.
     */
    @SuppressWarnings("unchecked")
    private void registerDisplayTest() {
        try {
            ClassLoader loader = HotswapMod.class.getClassLoader();
            Class<?> contextClass = Class.forName("net.minecraftforge.fml.ModLoadingContext", true, loader);
            Class<?> displayTestClass = Class.forName("net.minecraftforge.fml.IExtensionPoint$DisplayTest", true, loader);

            Object context = contextClass.getMethod("get").invoke(null);
            Supplier<Object> ignoreAll = (Supplier<Object>) displayTestClass.getField("IGNORE_ALL_VERSION").get(null);
            contextClass.getMethod("registerDisplayTest", Supplier.class).invoke(context, ignoreAll);
            HotswapAgent.log("Registered the display test: servers do not need this mod.");
        } catch (Throwable t) {
            // Not fatal: the mod still works, you just cannot join servers without it.
            HotswapAgent.log("Could not register the display test (" + t
                    + "). You may be unable to join servers that do not have this mod.");
        }
    }
}
