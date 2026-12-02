package dev.moon.hotwire.fabric.mixin.core.brigadier.tree;

import com.mojang.brigadier.tree.RootCommandNode;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = RootCommandNode.class, remap = false)
public abstract class RootCommandNodeMixin implements CommandRecorder.DispatcherRoot {
    @Unique
    private boolean hotwire$ofDispatcher;

    @Override
    public boolean hotwire$isOfDispatcher() {
        return this.hotwire$ofDispatcher;
    }

    @Override
    public void hotwire$markOfDispatcher() {
        this.hotwire$ofDispatcher = true;
    }
}
