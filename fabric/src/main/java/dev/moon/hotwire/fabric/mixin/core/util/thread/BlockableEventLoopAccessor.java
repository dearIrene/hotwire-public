package dev.moon.hotwire.fabric.mixin.core.util.thread;

import java.util.Queue;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
//? if >=26.1 {
import java.util.function.Supplier;
import net.minecraft.CrashReport;
import org.jspecify.annotations.Nullable;
//?}

@Mixin(BlockableEventLoop.class)
public interface BlockableEventLoopAccessor {
    @Accessor("pendingRunnables")
    Queue<Runnable> hotwire$getPending();

    //? if >=26.1 {
    @Accessor("delayedCrash")
    static @Nullable Supplier<CrashReport> hotwire$getDelayedCrash() {
        throw new AssertionError();
    }

    @Accessor("delayedCrash")
    static void hotwire$setDelayedCrash(@Nullable Supplier<CrashReport> crash) {
        throw new AssertionError();
    }
    //?}
}
