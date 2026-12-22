package dev.moon.hotwire.fabric.mixin.core.client;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.SimpleReloadInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SimpleReloadInstance.class)
public interface SimpleReloadInstanceAccessor {
    //? if >=1.21.5 {
    @Accessor("startedTasks")
    //?} else {
    /*@Accessor("startedTaskCounter")
    *///?}
    AtomicInteger hotwire$getStartedTasks();

    //? if >=1.21.5 {
    @Accessor("finishedTasks")
    //?} else {
    /*@Accessor("doneTaskCounter")
    *///?}
    AtomicInteger hotwire$getFinishedTasks();

    //? if >=1.21.5 {
    @Accessor("startedReloads")
    AtomicInteger hotwire$getStartedReloads();

    @Accessor("finishedReloads")
    AtomicInteger hotwire$getFinishedReloads();
    //?} else {
    /*@Accessor("startedReloads")
    int hotwire$getStartedReloads();

    @Accessor("finishedReloads")
    int hotwire$getFinishedReloads();
    *///?}

    @Accessor("preparingListeners")
    Set<PreparableReloadListener> hotwire$getPreparingListeners();
}
