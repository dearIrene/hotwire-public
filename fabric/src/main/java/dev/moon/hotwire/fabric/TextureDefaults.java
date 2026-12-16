package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.version.Spellings;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

final class TextureDefaults {
    private TextureDefaults() {
    }

    static @Nullable Object findDefault(Object container, Object place) {
        if (!(place instanceof Identifier id) || !(container instanceof Map<?, ?> entries)
                || !Spellings.TEXTURE_CLASS.isInstance(entries.get(id))) {
            return null;
        }
        Object[] made = new Object[1];
        GameHold.onGameAndWait(() -> made[0] = make(entries, id));
        return made[0];
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Object make(Map<?, ?> entries, Identifier id) {
        Minecraft game = Minecraft.getInstance();
        Object mods = entries.get(id);
        if (mods == null || game.getTextureManager().getTexture(id) != mods
                || game.getResourceManager().getResource(id).isEmpty()) {
            return null;
        }
        Map<Object, Object> open = (Map<Object, Object>) entries;
        open.remove(id);
        try {
            return game.getTextureManager().getTexture(id);
        } finally {
            open.put(id, mods);
        }
    }

    static void release(Object made) {
        if (Spellings.TEXTURE_CLASS.isInstance(made) && made instanceof AutoCloseable texture) {
            Minecraft.getInstance().execute(() -> {
                try {
                    texture.close();
                } catch (Exception e) {
                    return;
                }
            });
        }
    }
}
