package dev.moon.hotwire.fabric.mixin.core.blaze3d.platform;

import com.mojang.blaze3d.platform.NativeImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(NativeImage.class)
public abstract class NativeImageMixin {
    @Shadow
    private void checkAllocated() {
    }

    @Inject(method = "getLuminanceOrAlpha", at = @At("HEAD"), require = 0)
    private void hotwire$checkAllocated(CallbackInfoReturnable<Byte> result) {
        this.checkAllocated();
    }
}
