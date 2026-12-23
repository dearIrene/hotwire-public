package dev.moon.hotwire.fabric.mixin.core.client.gui.screens;

import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Screen.class)
public interface ScreenAccessor {
    @Accessor("initialized")
    boolean hotwire$isInitialized();
}
