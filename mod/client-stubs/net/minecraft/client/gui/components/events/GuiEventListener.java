package net.minecraft.client.gui.components.events;

/** COMPILE-ONLY stand-in. */
public interface GuiEventListener {
    default boolean m_6375_(double mouseX, double mouseY, int button) { return false; }
    default boolean m_7933_(int key, int scan, int modifiers) { return false; }
    default boolean m_6050_(double mouseX, double mouseY, double delta) { return false; }
}
