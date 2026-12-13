package dev.moon.hotwire.fabric.mixin.core.lwjgl.openal;

import dev.moon.hotwire.fabric.registration.SoundDevices;
import org.lwjgl.openal.ALC10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ALC10.class, remap = false)
public abstract class ALC10Mixin {
    @Inject(method = "nalcOpenDevice", at = @At("RETURN"), require = 0)
    private static void hotwire$noteOpened(long name, CallbackInfoReturnable<Long> info) {
        SoundDevices.noteOpened(info.getReturnValueJ(), false);
    }

    @Inject(method = "alcCloseDevice", at = @At("HEAD"), require = 0)
    private static void hotwire$noteClosed(long device, CallbackInfoReturnable<Boolean> info) {
        SoundDevices.noteClosed(device);
    }
}
