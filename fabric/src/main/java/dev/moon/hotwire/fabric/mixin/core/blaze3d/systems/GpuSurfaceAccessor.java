package dev.moon.hotwire.fabric.mixin.core.blaze3d.systems;

//? if >=26.2 && <26.3 {
/*import com.mojang.blaze3d.systems.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(GpuSurface.class)
public interface GpuSurfaceAccessor {
    @Accessor("hasImageAcquired")
    void hotwire$setImageAcquired(boolean acquired);

    @Accessor("hasBlittedTexture")
    void hotwire$setBlittedTexture(boolean blitted);
}
*///?} else {
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public interface GpuSurfaceAccessor {
}
//?}
