package dev.moon.hotwire.fabric.mixin.core.client.renderer.feature;

//? if >=26.2 {
import dev.moon.hotwire.fabric.version.AddedFeatureRenderers;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher")
public abstract class FeatureRenderDispatcherMixin {
    //? if >=26.2 {
    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void hotwire$noteDispatcher(CallbackInfo ci) {
        AddedFeatureRenderers.noteDispatcher(this);
    }
    //?}
}
