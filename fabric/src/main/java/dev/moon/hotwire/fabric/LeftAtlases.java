package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.mixin.core.client.renderer.texture.TextureAtlasAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LeftAtlases {
    private static final Logger LOGGER = LoggerFactory.getLogger(LeftAtlases.class);

    private static final Map<TextureAtlas, Long> UPLOADED = new WeakHashMap<>();

    private LeftAtlases() {
    }

    public static void noteUpload(TextureAtlas atlas) {
        UPLOADED.put(atlas, System.nanoTime());
    }

    static void uploadAgain(long since) {
        List<TextureAtlas> left = new ArrayList<>();
        UPLOADED.forEach((atlas, at) -> {
            if (at - since < 0 && !((TextureAtlasAccessor) atlas).hotwire$getAnimated().isEmpty()) {
                left.add(atlas);
            }
        });
        for (TextureAtlas atlas : left) {
            try {
                uploadAgain(atlas);
                LOGGER.info("[Hotwire] the atlas {} was put together again: no reload had made it with the switch's"
                        + " mods", atlas.location());
            } catch (RuntimeException | LinkageError e) {
                ((TextureAtlasAccessor) atlas).hotwire$setAnimated(List.of());
                LOGGER.warn("[Hotwire] the atlas {} could not be put together again; its moving pictures stand still",
                        atlas.location(), e);
            }
        }
    }

    private static void uploadAgain(TextureAtlas atlas) {
        TextureAtlasAccessor held = (TextureAtlasAccessor) atlas;
        Map<Identifier, TextureAtlasSprite> sprites = new HashMap<>();
        for (TextureAtlasSprite sprite : held.hotwire$getByName().values()) {
            sprite.contents().isTransparent(0, 0, 0);

            sprite.contents().increaseMipLevel(held.hotwire$getMipLevel());
            sprites.put(sprite.contents().name(), sprite);
        }
        TextureAtlasSprite missing = Objects.requireNonNull(sprites.get(MissingTextureAtlasSprite.getLocation()));

        held.hotwire$setSprites(List.of());
        atlas.upload(new SpriteLoader.Preparations(held.hotwire$getWidth(), held.hotwire$getHeight(),
                held.hotwire$getMipLevel(), missing, sprites, CompletableFuture.completedFuture(null)));
    }
}
