package dev.moon.hotwire.fabric.mixin.core.client.renderer.texture;

import dev.moon.hotwire.fabric.LeftAtlases;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin {
    @Inject(method = "upload", at = @At("RETURN"), require = 0)
    private void hotwire$noteUpload(SpriteLoader.Preparations preparations, CallbackInfo ci) {
        LeftAtlases.noteUpload((TextureAtlas) (Object) this);
    }
}
