package dev.moon.hotwire.fabric.mixin.core.server.packs.resources;

import java.util.List;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FallbackResourceManager.class)
public interface FallbackResourceManagerAccessor {
    @Accessor("fallbacks")
    List<?> hotwire$getFallbacks();
}
