package hotswap.mod;

import java.lang.reflect.Method;
import java.util.function.Consumer;

import hotswap.agent.HotswapAgent;
import net.minecraft.client.Minecraft;

/**
 * Client-only: opens the Hotswap menu when H is pressed.
 *
 * This class references Minecraft directly, so it must only ever be loaded on the game client.
 * MenuKey checks that first, and loads this class only then.
 */
public final class ClientMenu {

    private static final int KEY_H = 72;          // GLFW_KEY_H
    private static final int ACTION_PRESS = 1;    // GLFW_PRESS

    private ClientMenu() {
    }

    /** Called by MenuKey, through reflection. Registers the key listener on Forge's event bus. */
    public static void install() throws Exception {
        ClassLoader loader = ClientMenu.class.getClassLoader();
        Class<?> keyEvent = Class.forName("net.minecraftforge.client.event.InputEvent$Key", true, loader);
        Class<?> forgeClass = Class.forName("net.minecraftforge.common.MinecraftForge", true, loader);
        Class<?> busClass = Class.forName("net.minecraftforge.eventbus.api.IEventBus", true, loader);
        Class<?> priorityClass = Class.forName("net.minecraftforge.eventbus.api.EventPriority", true, loader);

        Object bus = forgeClass.getField("EVENT_BUS").get(null);
        Object normal = priorityClass.getField("NORMAL").get(null);
        Method getKey = keyEvent.getMethod("getKey");
        Method getAction = keyEvent.getMethod("getAction");

        Consumer<Object> listener = event -> onKey(event, getKey, getAction);
        busClass.getMethod("addListener", priorityClass, boolean.class, Class.class, Consumer.class)
                .invoke(bus, normal, Boolean.FALSE, keyEvent, listener);
    }

    private static void onKey(Object event, Method getKey, Method getAction) {
        try {
            if ((Integer) getKey.invoke(event) != KEY_H || (Integer) getAction.invoke(event) != ACTION_PRESS) {
                return;
            }
            Minecraft mc = Minecraft.m_91087_();  // getInstance (m_91087_)
            // Only when no other screen (chat, inventory, options...) is open.
            if (mc.f_91080_ == null) {  // screen (f_91080_)
                mc.m_91152_(new HotswapScreen());  // setScreen (m_91152_)
            }
        } catch (Throwable t) {
            HotswapAgent.log("Could not open the Hotswap menu: " + t);
        }
    }
}
