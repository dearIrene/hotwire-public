package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.Set;
import net.fabricmc.fabric.impl.client.rendering.ColorResolverRegistryImpl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ColorResolver;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WorldTintCaches {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldTintCaches.class);
    private static FieldSlots.@Nullable Slot caches;
    private static boolean looked;
    private static boolean gone;

    private static WeakReference<@Nullable ClientLevel> ticked = new WeakReference<>(null);
    private static int counted;

    private WorldTintCaches() {
    }

    public static void tick(Minecraft game) {
        if (gone) {
            return;
        }
        try {
            follow(game);
        } catch (LinkageError e) {
            gone = true;
            LOGGER.warn("[Hotwire] the open world's tint caches cannot follow this Fabric API's color resolvers", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void follow(Minecraft game) {
        ClientLevel level = game.level;
        if (level == null) {
            return;
        }
        int count = ColorResolverRegistryImpl.getCustomResolvers().size();
        if (ticked.refersTo(level) && count == counted) {
            return;
        }
        boolean sameWorld = ticked.refersTo(level);
        ticked = new WeakReference<>(level);
        counted = count;

        FieldSlots.Slot field = sameWorld ? find() : null;
        if (field == null) {
            return;
        }
        try {
            Reference2ReferenceMap<ColorResolver, BlockTintCache> had =
                    (Reference2ReferenceMap<ColorResolver, BlockTintCache>) field.get(level);
            Set<ColorResolver> resolvers = ColorResolverRegistryImpl.getCustomResolvers();
            if (had == null || had.size() == resolvers.size()) {
                return;
            }

            Reference2ReferenceMap<ColorResolver, BlockTintCache> now = new Reference2ReferenceOpenHashMap<>();
            for (ColorResolver resolver : resolvers) {
                BlockTintCache cache = had.get(resolver);
                now.put(resolver, cache != null ? cache
                        : new BlockTintCache(pos -> level.calculateBlockTint(pos, resolver)));
            }
            field.set(level, now);
            LOGGER.info("[Hotwire] the open world's tint caches follow the {} color resolvers mods register now (it had"
                    + " {})", now.size(), had.size());
        } catch (IllegalAccessException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the open world's tint caches could not follow the color resolvers", e);
            caches = null;
        }
    }

    private static FieldSlots.@Nullable Slot find() {
        if (!looked) {
            looked = true;
            for (FieldSlots.Slot field : Fields.getDeclared(ClientLevel.class)) {
                if (field.getName().endsWith("customColorCache")
                        && Reference2ReferenceMap.class.isAssignableFrom(field.getType())) {
                    caches = field;
                }
            }
        }
        return caches;
    }
}
