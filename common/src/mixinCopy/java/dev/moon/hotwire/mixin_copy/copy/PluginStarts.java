package dev.moon.hotwire.mixin_copy.copy;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;

final class PluginStarts {
    static final String KEY = "hotwire:starts";
    private static final String REGISTRARS = "com.bawnorton.mixinsquared.";

    private static byte[] started = new byte[0];
    private static List<IExtension> registered = List.of();
    private static Map<String, IMixinConfigPlugin> plugins = Map.of();

    private static boolean again;

    private PluginStarts() {
    }

    static void startAgain() {
        again = true;
    }

    static void begin() {
        boolean heard = ModsView.begin() && !again;
        again = false;
        List<IExtension> extensions = findExtensions();
        if (extensions == null) {
            if (!heard) {
                Thread.currentThread().setContextClassLoader(CopyMixinService.renewMods());
            }
            return;
        }
        byte[] wanted = Objects.requireNonNullElse(CopyMixinService.findConfig(KEY), new byte[0]);
        if (heard && Arrays.equals(wanted, started) && findMods(extensions).equals(registered)) {
            return;
        }
        started = new byte[0];
        extensions.removeIf(ModsLoader::isMods);
        clearRegistrar("canceller.MixinCancellerRegistrar", "cancellers");
        clearRegistrar("adjuster.MixinAnnotationAdjusterRegistrar", "adjusters");
        ModsLoader mods = CopyMixinService.renewMods();
        Thread.currentThread().setContextClassLoader(mods);
        Map<String, IMixinConfigPlugin> made = new HashMap<>();
        Set<String> known = new HashSet<>();
        for (String line : new String(wanted, StandardCharsets.UTF_8).lines().toList()) {
            String[] parts = line.split("\t", -1);
            if (parts.length < 4) {
                continue;
            }
            known.addAll(List.of(parts).subList(3, parts.length));
            try {
                IMixinConfigPlugin plugin = Class.forName(parts[2], true, mods).asSubclass(IMixinConfigPlugin.class)
                        .getConstructor().newInstance();
                plugin.onLoad(parts[1]);
                made.put(parts[0], plugin);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                new CopyLogger("starts").info("the plugin {} of {} could not be started: {}", parts[2], parts[0], e);
            }
        }

        extensions.removeIf(one -> ModsLoader.isMods(one) && !known.contains(one.getClass().getName()));
        plugins = made;
        registered = findMods(extensions);
        started = wanted;
    }

    static @Nullable IMixinConfigPlugin find(@Nullable String config) {
        return config == null ? null : plugins.get(config);
    }

    private static List<IExtension> findMods(List<IExtension> extensions) {
        return extensions.stream().filter(ModsLoader::isMods).toList();
    }

    @SuppressWarnings("unchecked")
    private static @Nullable List<IExtension> findExtensions() {
        Field field = CopyMixinInternals.findExtensionList();
        if (field == null) {
            return null;
        }
        try {
            return (List<IExtension>) field.get(Objects.requireNonNull(CopyMixinService.getTransformer())
                    .getExtensions());
        } catch (IllegalAccessException e) {
            return null;
        }
    }

    private static void clearRegistrar(String name, String field) {
        try {
            Field held = Class.forName(REGISTRARS + name, true, PluginStarts.class.getClassLoader())
                    .getDeclaredField(field);
            held.setAccessible(true);
            ((Collection<?>) held.get(null)).removeIf(ModsLoader::isMods);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
        }
    }
}
