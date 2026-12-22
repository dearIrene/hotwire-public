package dev.moon.hotwire.fabric.version;

import java.util.Map;
//? if >=1.21.9 {
import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
//? if >=26.1 {
import net.minecraft.client.resources.model.sprite.AtlasManager;
//?} else {
/*import net.minecraft.client.resources.model.AtlasManager;
*///?}
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//?}

public final class LateAtlases {
    //? if >=1.21.9 {
    private static final Logger LOGGER = LoggerFactory.getLogger(LateAtlases.class);
    //?}

    private LateAtlases() {
    }

    public static void follow(Map<Object, Object> replaced) {
        //? if >=1.21.9 {
        replaced.forEach((old, made) -> {
            if (old instanceof List<?> before && made instanceof List<?> now && !now.isEmpty()
                    && now.getFirst() instanceof AtlasManager.AtlasConfig) {
                GameHold.onGameAndWait(() -> {
                    try {
                        follow(getConfigs(before), getConfigs(now));
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        LOGGER.warn("[Hotwire] the atlas manager could not take the atlases the mods list now", e);
                    }
                });
            }
        });
        //?}
    }

    //? if >=1.21.9 {
    private static List<AtlasManager.AtlasConfig> getConfigs(List<?> list) {
        return list.stream().map(AtlasManager.AtlasConfig.class::cast).toList();
    }

    private static void follow(List<AtlasManager.AtlasConfig> before, List<AtlasManager.AtlasConfig> now)
            throws ReflectiveOperationException {
        AtlasManager manager = Minecraft.getInstance().getAtlasManager();

        Map<Object, Object> byTexture = null;
        Map<Object, Object> byDefinition = null;
        Object entry = null;
        for (FieldSlots.Slot field : Fields.getDeclared(AtlasManager.class)) {
            if (field.isStatic() || !(field.get(manager) instanceof Map<?, ?> map) || map.isEmpty()) {
                continue;
            }
            Map.Entry<?, ?> first = map.entrySet().iterator().next();
            AtlasManager.AtlasConfig config = findConfig(first.getValue());
            if (config != null) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> entries = (Map<Object, Object>) map;
                entry = first.getValue();
                if (first.getKey().equals(config.textureId())) {
                    byTexture = entries;
                } else {
                    byDefinition = entries;
                }
            }
        }
        if (entry == null || byTexture == null || byDefinition == null) {
            throw new IllegalStateException("its maps are not as they were");
        }
        TextureManager textures = Minecraft.getInstance().getTextureManager();
        Constructor<?> making = entry.getClass().getDeclaredConstructor(TextureAtlas.class,
                AtlasManager.AtlasConfig.class);
        making.setAccessible(true);
        List<Object> changed = new ArrayList<>();
        for (AtlasManager.AtlasConfig gone : before) {
            if (!now.contains(gone) && byTexture.remove(gone.textureId()) != null) {
                byDefinition.remove(gone.definitionLocation());
                textures.release(gone.textureId());
                changed.add(gone.textureId());
            }
        }
        for (AtlasManager.AtlasConfig config : now) {
            if (!byTexture.containsKey(config.textureId())) {
                //? if >=26.4 {
                /*TextureAtlas atlas = new TextureAtlas(textures, config.textureId());
                *///?} else {
                TextureAtlas atlas = new TextureAtlas(config.textureId());
                textures.register(config.textureId(), atlas);
                //?}
                Object made = making.newInstance(atlas, config);
                byTexture.put(config.textureId(), made);
                byDefinition.put(config.definitionLocation(), made);
                changed.add(config.textureId());
            }
        }
        LOGGER.info("[Hotwire] the atlas manager follows the mods' list of atlases: {}", changed);
    }

    private static AtlasManager.@Nullable AtlasConfig findConfig(Object entry) throws IllegalAccessException {
        if (entry.getClass().getNestHost() == AtlasManager.class) {
            for (FieldSlots.Slot field : Fields.getDeclared(entry.getClass())) {
                if (!field.isStatic() && field.get(entry) instanceof AtlasManager.AtlasConfig config) {
                    return config;
                }
            }
        }
        return null;
    }
    //?}
}
