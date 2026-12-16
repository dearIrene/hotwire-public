package dev.moon.hotwire.fabric.mixin.core.core;

import dev.moon.hotwire.fabric.add.OpenRegistries;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MappedRegistry.class)
public abstract class MappedRegistryMixin implements OpenRegistries.IntrusiveRegistry, OpenRegistries.HeldRegistry {
    @Unique
    private boolean hotwire$intrusive;

    @Unique
    private volatile boolean hotwire$held;

    @Group(name = "noteIntrusive")
    @Inject(method = "<init>*", at = @At("RETURN"))
    private void hotwire$noteIntrusive(CallbackInfo ci) {
        this.hotwire$intrusive = ((MappedRegistryAccessor) this).hotwire$getUnregisteredIntrusiveHolders() != null;
    }

    @Override
    public boolean hotwire$isIntrusive() {
        return this.hotwire$intrusive;
    }

    @Group(name = "passHeldOpen")
    @Inject(method = "freeze", at = @At("HEAD"), cancellable = true)
    private void hotwire$passHeldOpen(CallbackInfoReturnable<Registry<?>> cir) {
        if (this.hotwire$held) {
            cir.setReturnValue((Registry<?>) (Object) this);
        }
    }

    @Override
    public void hotwire$setHeld(boolean held) {
        this.hotwire$held = held;
    }
}
