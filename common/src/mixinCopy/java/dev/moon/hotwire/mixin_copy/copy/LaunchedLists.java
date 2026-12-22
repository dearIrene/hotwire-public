package dev.moon.hotwire.mixin_copy.copy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.transformer.Config;

final class LaunchedLists {
    private record Kept(IMixinConfig config, Field field, @Nullable List<?> listed) {
    }

    private static List<Kept> kept = List.of();

    private LaunchedLists() {
    }

    static void keep(Set<String> launched) {
        List<Kept> found = new ArrayList<>();
        for (Config one : Mixins.getConfigs()) {
            IMixinConfig config = one.getConfig();

            String named = config.getMixinPackage() == null ? "" : config.getMixinPackage();
            String prefix = named.isEmpty() || named.endsWith(".") ? named : named + ".";
            List<Kept> own = new ArrayList<>();
            boolean ran = false;
            for (Field field : CopyMixinInternals.listed()) {
                List<?> listed = read(config, field);
                own.add(new Kept(config, field, listed == null ? null : new ArrayList<>(listed)));
                ran |= listed != null && listed.stream().anyMatch(name -> launched.contains(prefix + name));
            }
            if (ran) {
                found.addAll(own);
            }
        }
        kept = found;
    }

    static void load(IMixinConfigPlugin plugin, String mixinPackage) {
        plugin.onLoad(mixinPackage);
        for (Kept one : kept) {
            List<?> now = read(one.config(), one.field());
            if (one.listed() != null && !one.listed().equals(now)) {
                try {
                    one.field().set(one.config(), new ArrayList<>(one.listed()));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("a config's mixins could not be put back: " + e, e);
                }
            }
        }
    }

    private static @Nullable List<?> read(IMixinConfig config, Field field) {
        try {
            return (List<?>) field.get(config);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("a config's mixins could not be read: " + e, e);
        }
    }
}
