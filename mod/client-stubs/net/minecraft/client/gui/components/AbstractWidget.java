package net.minecraft.client.gui.components;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;

/** COMPILE-ONLY stand-in. f_93623_ = active, f_93624_ = visible (real SRG names). */
public abstract class AbstractWidget implements GuiEventListener, Renderable, NarratableEntry {
    public boolean f_93623_ = true;
    public boolean f_93624_ = true;
    public void m_88315_(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
}
