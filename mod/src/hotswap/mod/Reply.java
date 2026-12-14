package hotswap.mod;

import hotswap.agent.ChatNotifierAccess;
import hotswap.agent.HotswapAgent;

/**
 * Shows one line in the player's chat.
 *
 * First choice is the agent that was injected into the game: its chat code is the one that is
 * known to work in the real game (it has the permissions to look inside Minecraft). The agent
 * lives in the system class loader, a different class loader than this mod, so it is reached
 * through reflection. If the agent is not there, this mod's own copy of the chat code is used.
 */
final class Reply {

    private Reply() {
    }

    static void send(String text) {
        try {
            Class<?> agent = Class.forName("hotswap.agent.HotswapAgent", true, ClassLoader.getSystemClassLoader());
            Object sent = agent.getMethod("sendChat", String.class).invoke(null, text);
            if (Boolean.TRUE.equals(sent)) {
                return;
            }
        } catch (Throwable ignored) {
            // The agent is not loaded (yet); use the fallback.
        }
        try {
            ChatNotifierAccess.show(text, Reply.class.getClassLoader());
        } catch (Throwable t) {
            HotswapAgent.log("Could not show a line in chat: " + t);
        }
    }
}
