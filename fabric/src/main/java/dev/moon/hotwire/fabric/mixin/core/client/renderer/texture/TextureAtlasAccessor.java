package dev.moon.hotwire.fabric.mixin.core.client.renderer.texture;

import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TextureAtlas.class)
public interface TextureAtlasAccessor {
    //? if >=1.21.11 {
    @Accessor("animatedTexturesStates")
    List<?> hotwire$getAnimated();

    @Accessor("animatedTexturesStates")
    void hotwire$setAnimated(List<?> animated);

    @Accessor("maxMipLevel")
    int hotwire$getMipLevel();
    //?} else {
    /*@Accessor("animatedTextures")
    List<?> hotwire$getAnimated();

    @Accessor("animatedTextures")
    void hotwire$setAnimated(List<?> animated);

    @Accessor("mipLevel")
    int hotwire$getMipLevel();
    *///?}

    @Accessor("sprites")
    void hotwire$setSprites(List<?> sprites);

    @Accessor("texturesByName")
    Map<?, TextureAtlasSprite> hotwire$getByName();

    @Accessor("width")
    int hotwire$getWidth();

    @Accessor("height")
    int hotwire$getHeight();
}
