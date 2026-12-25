package dev.moon.hotwire.fabric.mixin.core.fabric.base.event;

import dev.moon.hotwire.fabric.registration.EventRecorder;
import java.util.Map;
import java.util.Objects;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.ArrayBackedEvent", remap = false)
public abstract class ArrayBackedEventMixin {
    @Shadow
    @Final
    private Map<?, Object> phases;

    @Group(name = "onRegistering")
    @Inject(method = "register*", at = {@At(value = "INVOKE",
            target = "Lnet/fabricmc/fabric/impl/base/event/ArrayBackedEvent;rebuildInvoker(I)V"),
        @At(value = "INVOKE", target = "Lnet/fabricmc/fabric/impl/base/event/ArrayBackedEvent;update()V")})
    private void hotwire$onRegistering(@Coerce Object phase, Object listener, CallbackInfo ci) {
        EventRecorder.onRegistering(this, Objects.requireNonNull(this.phases.get(phase)), listener);
    }
}
