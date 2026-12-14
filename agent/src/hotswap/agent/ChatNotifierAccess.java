package hotswap.agent;

/**
 * Public doorway to the package-private ChatNotifier, for the Forge mod part of this jar.
 * Used to show a message in chat when the agent could not be loaded (so there is no
 * Instrumentation): the classes are found through the given class loader instead.
 */
public final class ChatNotifierAccess {

    private ChatNotifierAccess() {
    }

    public static void show(String text, ClassLoader loader) {
        ChatNotifier.Result result = new ChatNotifier(null, loader).show(text);
        HotswapAgent.log("Chat (from the mod): " + result.status
                + (result.detail.isEmpty() ? "" : " - " + result.detail));
    }
}
