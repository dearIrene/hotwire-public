package net.minecraft.client.gui.components;

import net.minecraft.network.chat.Component;

/** COMPILE-ONLY stand-in. */
public class Button extends AbstractWidget {
    public interface OnPress { void m_93750_(Button button); }
    public static class Builder {
        public Builder m_252987_(int x, int y, int width, int height) { return this; }
        public Button m_253136_() { return null; }
    }
    public static Builder m_253074_(Component text, OnPress onPress) { return null; }
}
