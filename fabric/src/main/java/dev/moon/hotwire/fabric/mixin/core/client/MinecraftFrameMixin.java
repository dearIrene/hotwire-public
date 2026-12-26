package dev.moon.hotwire.fabric.mixin.core.client;

//? if >=26.2
import dev.moon.hotwire.fabric.FrameRecovery;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
//? if >=26.2 {
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}

@Mixin(value = Minecraft.class, priority = 100)
public abstract class MinecraftFrameMixin {
    //? if >=26.2 {
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"), require = 0)
    private void hotwire$noteBegun(boolean advance, CallbackInfo ci) {
        FrameRecovery.noteFrame(1);
    }

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), require = 0)
    private void hotwire$noteEnded(boolean advance, CallbackInfo ci) {
        FrameRecovery.noteFrame(-1);
    }
    //?}
}
