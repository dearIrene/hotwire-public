package dev.moon.hotwire.fabric.mixin.core.client.resources.language;

import dev.moon.hotwire.fabric.OffWords;
import net.minecraft.client.resources.language.LanguageManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LanguageManager.class)
public abstract class LanguageManagerMixin {
    @Group(name = "waitForOwnWords")
    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void hotwire$waitForOwnWords(CallbackInfo ci) {
        OffWords.beforeGameLoad();
    }
}
