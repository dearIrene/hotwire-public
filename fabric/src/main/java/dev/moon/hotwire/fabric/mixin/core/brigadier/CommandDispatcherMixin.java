package dev.moon.hotwire.fabric.mixin.core.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.RootCommandNode;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import dev.moon.hotwire.fabric.registration.NetworkHandlers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = CommandDispatcher.class, remap = false)
public abstract class CommandDispatcherMixin<S> {
    @Group(name = "markRoot")
    @Inject(method = "<init>(Lcom/mojang/brigadier/tree/RootCommandNode;)V", at = @At("RETURN"))
    private void hotwire$markRoot(RootCommandNode<S> root, CallbackInfo ci) {
        if ((Object) root instanceof CommandRecorder.DispatcherRoot marked) {
            marked.hotwire$markOfDispatcher();
        } else {
            NetworkHandlers.noteMissing(root.getClass());
        }
    }
}
