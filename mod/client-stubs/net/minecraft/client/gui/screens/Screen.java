package net.minecraft.client.gui.screens;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.network.chat.Component;

/** COMPILE-ONLY stand-in. Method names and the generic bound match the real Forge 1.20.1 class. */
public abstract class Screen implements GuiEventListener, Renderable {
    public int f_96543_;
    public int f_96544_;
    protected Font f_96547_;
    protected Screen(Component title) { }
    public void m_88315_(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
    protected void m_7856_() { }
    public void m_7379_() { }
    public boolean m_7043_() { return false; }
    protected <T extends GuiEventListener & Renderable & NarratableEntry> T m_142416_(T widget) { return widget; }
}
