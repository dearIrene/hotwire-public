package dev.moon.hotwire.fabric.mixin.core.client.particle;

import java.util.List;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//? if >=1.21.9 {
@Mixin(targets = "net.minecraft.client.particle.ParticleResources$MutableSpriteSet")
//?} else {
/*@Mixin(targets = "net.minecraft.client.particle.ParticleEngine$MutableSpriteSet")
*///?}
public abstract class MutableSpriteSetMixin {
    @Unique
    private static @Nullable List<TextureAtlasSprite> hotwire$lastGiven;

    @Shadow
    private List<TextureAtlasSprite> sprites;

    @Group(name = "giveStandIns")
    @Inject(method = "<init>", at = @At("RETURN"))
    private void hotwire$giveStandIns(CallbackInfo ci) {
        List<TextureAtlasSprite> given = hotwire$lastGiven;
        if (given != null) {
            this.sprites = given;
        }
    }

    @Group(name = "noteGiven")
    @Inject(method = "rebind", at = @At("RETURN"))
    private void hotwire$noteGiven(List<TextureAtlasSprite> given, CallbackInfo ci) {
        hotwire$lastGiven = this.sprites;
    }
}
