package dev.moon.hotwire.fabric.mixin.core.server.packs.resources;

import java.util.Map;
import net.minecraft.server.packs.resources.FallbackResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MultiPackResourceManager.class)
public interface MultiPackResourceManagerAccessor {
    @Accessor("namespacedManagers")
    Map<String, FallbackResourceManager> hotwire$getNamespacedManagers();
}
