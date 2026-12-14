package hotswap.mod;

import hotswap.agent.HotswapAgent;

/**
 * Sets up the H key for the menu, but only on the game client.
 *
 * Servers do not have Forge's client classes, so the check below fails there and nothing
 * else happens. ClientMenu (which needs Minecraft's classes) is loaded only after the check.
 */
final class MenuKey {

    private MenuKey() {
    }

    static void register() {
        try {
            ClassLoader loader = MenuKey.class.getClassLoader();
            Class.forName("net.minecraftforge.client.event.InputEvent$Key", false, loader);
            Class.forName("hotswap.mod.ClientMenu", true, loader).getMethod("install").invoke(null);
            HotswapAgent.log("Press H in the game to open the Hotswap menu.");
        } catch (ClassNotFoundException e) {
            // Dedicated server: no menu, nothing to do.
        } catch (Throwable t) {
            HotswapAgent.log("Could not set up the Hotswap menu (" + t + ").");
        }
    }
}
