package dev.moon.hotwire.fabric.mixin.core.brigadier.tree;

import com.mojang.brigadier.tree.RootCommandNode;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import dev.moon.hotwire.registration.WalkedTree;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = RootCommandNode.class, remap = false)
public abstract class RootCommandNodeMixin implements CommandRecorder.DispatcherRoot {
    @Unique
    private boolean hotwire$ofDispatcher;

    @Unique
    private @Nullable WalkedTree hotwire$walked;

    @Override
    public @Nullable WalkedTree hotwire$getWalked() {
        return this.hotwire$walked;
    }

    @Override
    public void hotwire$setWalked(@Nullable WalkedTree walked) {
        this.hotwire$walked = walked;
    }

    @Override
    public boolean hotwire$isOfDispatcher() {
        return this.hotwire$ofDispatcher;
    }

    @Override
    public void hotwire$markOfDispatcher() {
        this.hotwire$ofDispatcher = true;
    }
}
