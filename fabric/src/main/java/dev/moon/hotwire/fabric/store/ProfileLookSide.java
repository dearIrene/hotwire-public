package dev.moon.hotwire.fabric.store;

import dev.moon.hotwire.config.ProfileLooks;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.repository.PackRepository;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ProfileLookSide implements ProfileLooks.Side {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProfileLookSide.class);

    @Override
    public ProfileLooks.Look read() {
        Minecraft game = Minecraft.getInstance();
        List<String> packs = game.options == null ? List.of() : List.copyOf(game.options.resourcePacks);
        String shader = null;
        boolean on = false;
        try {
            Object config = PackFolders.findIrisConfig();
            if (config != null) {
                if (config.getClass().getMethod("getShaderPackName").invoke(config) instanceof Optional<?> name) {
                    shader = name.map(String::valueOf).orElse(null);
                }
                on = Boolean.TRUE.equals(config.getClass().getMethod("areShadersEnabled").invoke(config));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.debug("[Hotwire] Iris's shader could not be read: {}", e.toString());
        }
        return new ProfileLooks.Look(packs, shader, on);
    }

    @Override
    public void apply(ProfileLooks.Look look, boolean packs, boolean shaders) {
        Minecraft game = Minecraft.getInstance();
        game.execute(() -> {
            if (packs && game.options != null && !look.packs().equals(game.options.resourcePacks)) {
                this.putPacks(game, look.packs());
            }
            if (shaders) {
                this.putShader(look.shader(), look.shadersOn());
            }
        });
    }

    private void putPacks(Minecraft game, List<String> chosen) {
        PackRepository repository = game.getResourcePackRepository();
        repository.reload();

        repository.setSelected(chosen.stream().filter(repository::isAvailable).toList());
        game.options.updateResourcePacks(repository);

        chosen.stream().filter(id -> !game.options.resourcePacks.contains(id)).forEach(game.options.resourcePacks::add);
        game.options.save();
    }

    private void putShader(@Nullable String name, boolean on) {
        try {
            Object config = PackFolders.findIrisConfig();
            Class<?> iris = PackFolders.findIris();
            if (config == null || iris == null) {
                return;
            }
            Object now = config.getClass().getMethod("getShaderPackName").invoke(config);
            boolean wasOn = Boolean.TRUE.equals(config.getClass().getMethod("areShadersEnabled").invoke(config));
            String was = now instanceof Optional<?> chosen ? chosen.map(String::valueOf).orElse(null) : null;
            if (wasOn == on && Objects.equals(was, name)) {
                return;
            }
            if (name != null) {
                config.getClass().getMethod("setShaderPackName", String.class).invoke(config, name);
            }
            config.getClass().getMethod("setShadersEnabled", boolean.class).invoke(config, on);
            config.getClass().getMethod("save").invoke(config);
            iris.getMethod("reload").invoke(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] the profile's shader could not be put back", e);
        }
    }
}
