package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.version.Spellings;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
//? if >=26.4 {
/*import net.minecraft.client.renderer.texture.CubemapTextureProvider;
*///?} elif >=1.21.6 {
import net.minecraft.client.renderer.texture.CubeMapTexture;
//?}
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class TextureDefaults {
    private static final Logger LOGGER = LoggerFactory.getLogger("Hotwire");

    //? if >=1.21.6 {
    private static final Identifier PANORAMA = Identifier.withDefaultNamespace(
            "textures/gui/title/background/panorama");
    //?}

    private TextureDefaults() {
    }

    static @Nullable Object findDefault(Object container, Object place) {
        if (!(place instanceof Identifier id) || !(container instanceof Map<?, ?> entries)
                || !Spellings.TEXTURE_CLASS.isInstance(entries.get(id))) {
            return null;
        }
        AtomicReference<@Nullable Object> made = new AtomicReference<>();
        GameHold.onGameAndWait(() -> made.set(make(entries, id)));
        return made.get();
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Object make(Map<?, ?> entries, Identifier id) {
        Minecraft game = Minecraft.getInstance();
        Object mods = entries.get(id);
        if (mods == null || !isManagers(game.getTextureManager(), entries)) {
            return null;
        }
        if (game.getResourceManager().getResource(id).isEmpty()) {
            return game.getTextureManager().getTexture(MissingTextureAtlasSprite.getLocation());
        }
        Map<Object, Object> open = (Map<Object, Object>) entries;
        open.remove(id);
        try {
            return game.getTextureManager().getTexture(id);
        } finally {
            open.put(id, mods);
        }
    }

    static void loadPanorama() {
        //? if >=1.21.6 {
        TextureManager textures = Minecraft.getInstance().getTextureManager();
        List<Map<?, ?>> entries = findEntries(textures);
        if (entries.isEmpty() || entries.stream().anyMatch(map -> map.containsKey(PANORAMA))) {
            return;
        }
        GameHold.onGameAndWait(() -> {
            //? if >=26.4 {
            /*textures.registerProvider(PANORAMA, new CubemapTextureProvider());
            textures.getTexture(PANORAMA);
            *///?} else {
            textures.registerAndLoad(PANORAMA, new CubeMapTexture(PANORAMA));
            //?}
            LOGGER.info("[Hotwire] the title screen's panorama, which a mod's stood in for, was loaded");
        });
        //?}
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isManagers(TextureManager textures, Map<?, ?> entries) {
        return findEntries(textures).stream().anyMatch(map -> map == entries);
    }

    private static List<Map<?, ?>> findEntries(TextureManager textures) {
        List<Map<?, ?>> found = new ArrayList<>();
        for (Field field : TextureManager.class.getDeclaredFields()) {
            if (Map.class.isAssignableFrom(field.getType()) && !Modifier.isStatic(field.getModifiers())) {
                try {
                    field.setAccessible(true);
                    if (field.get(textures) instanceof Map<?, ?> entries) {
                        found.add(entries);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LOGGER.debug("[Hotwire] the texture manager's {} could not be read: {}", field.getName(),
                            e.toString());
                }
            }
        }
        return found;
    }

    @SuppressWarnings("ReferenceEquality")
    static void release(Object made) {
        if (Spellings.TEXTURE_CLASS.isInstance(made) && made instanceof AutoCloseable texture) {
            Minecraft.getInstance().execute(() -> {
                Object missing = Minecraft.getInstance().getTextureManager()
                        .getTexture(MissingTextureAtlasSprite.getLocation());
                if (made == missing) {
                    return;
                }
                try {
                    texture.close();
                } catch (Exception e) {
                    LOGGER.debug("[Hotwire] a texture made in place of a mod's did not close: {}", e.toString());
                }
            });
        }
    }
}
