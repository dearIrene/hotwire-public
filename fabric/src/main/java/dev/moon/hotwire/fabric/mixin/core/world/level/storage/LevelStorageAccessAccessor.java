package dev.moon.hotwire.fabric.mixin.core.world.level.storage;

import net.minecraft.util.DirectoryLock;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelStorageSource.LevelStorageAccess.class)
public interface LevelStorageAccessAccessor {
    @Accessor("lock")
    DirectoryLock hotwire$getLock();
}
