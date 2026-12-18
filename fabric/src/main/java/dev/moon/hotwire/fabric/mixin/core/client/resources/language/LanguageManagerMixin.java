package dev.moon.hotwire.fabric.mixin.core.client.resources.language;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.moon.hotwire.fabric.OffWords;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(LanguageManager.class)
public abstract class LanguageManagerMixin {
    @WrapMethod(method = "onResourceManagerReload", require = 0)
    private void hotwire$loadAlone(ResourceManager resources, Operation<Void> original) {
        boolean locked = OffWords.lockForGameLoad();
        try {
            original.call(resources);
        } finally {
            OffWords.unlockAfterGameLoad(locked);
        }
    }
}
