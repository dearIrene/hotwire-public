package dev.moon.hotwire.fabric.mixin.core.blaze3d.platform;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.moon.hotwire.fabric.screen.RootScreen;
import dev.moon.hotwire.fabric.version.Spellings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
//? if >=1.21.2 {
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import org.spongepowered.asm.mixin.Shadow;
//?} else {
/*import net.minecraft.client.Minecraft;
*///?}

//? if >=1.21.2 {
@Mixin(FramerateLimitTracker.class)
public abstract class FramerateLimitTrackerMixin {
    private static final int MENU_LIMIT = 60;

    @Shadow
    private int framerateLimit;

    @ModifyReturnValue(method = "getFramerateLimit", at = @At("RETURN"), require = 0)
    private int hotwire$uncapScreens(int limit) {
        return limit == MENU_LIMIT && Spellings.openScreen() instanceof RootScreen ? this.framerateLimit : limit;
    }
}
//?} else {
/*@Mixin(Minecraft.class)
public abstract class FramerateLimitTrackerMixin {
    private static final int MENU_LIMIT = 60;

    @ModifyReturnValue(method = "getFramerateLimit", at = @At("RETURN"), require = 0)
    private int hotwire$uncapScreens(int limit) {
        return limit == MENU_LIMIT && Spellings.openScreen() instanceof RootScreen
                ? ((Minecraft) (Object) this).getWindow().getFramerateLimit() : limit;
    }
}
*///?}
