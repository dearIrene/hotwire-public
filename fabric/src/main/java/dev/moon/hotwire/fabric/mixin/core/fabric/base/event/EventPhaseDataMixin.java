package dev.moon.hotwire.fabric.mixin.core.fabric.base.event;

import dev.moon.hotwire.fabric.registration.EventRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.EventPhaseData", remap = false)
public abstract class EventPhaseDataMixin {
    @Inject(method = "addListener", at = @At("TAIL"), require = 0)
    private void hotwire$onAdded(Object listener, CallbackInfo ci) {
        EventRecorder.onAdded(this, listener);
    }
}
