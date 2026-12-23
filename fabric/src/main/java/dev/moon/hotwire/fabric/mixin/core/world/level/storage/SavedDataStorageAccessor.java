package dev.moon.hotwire.fabric.mixin.core.world.level.storage;

import java.util.Map;
//? if >=26.1 {
import net.minecraft.world.level.storage.SavedDataStorage;
//?} else {
/*import net.minecraft.world.level.storage.DimensionDataStorage;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

//? if >=26.1 {
@Mixin(SavedDataStorage.class)
//?} else {
/*@Mixin(DimensionDataStorage.class)
*///?}
public interface SavedDataStorageAccessor {
    @Accessor("cache")
    Map<Object, Object> hotwire$getCache();
}
