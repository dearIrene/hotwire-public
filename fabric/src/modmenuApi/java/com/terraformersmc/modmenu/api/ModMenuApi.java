package com.terraformersmc.modmenu.api;

import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public interface ModMenuApi {
    static Screen createModsScreen(Screen previous) {
        try {
            return Class.forName("com.terraformersmc.modmenu.gui.ModsScreen").asSubclass(Screen.class)
                    .getConstructor(Screen.class).newInstance(previous);
        } catch (ReflectiveOperationException | LinkageError e) {
            return previous;
        }
    }

    static @Nullable Component createModsButtonText() {
        try {
            return (Component) Class.forName("com.terraformersmc.modmenu.ModMenu")
                    .getMethod("createModsButtonText", boolean.class).invoke(null, true);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    default @Nullable ConfigScreenFactory<?> getModConfigScreenFactory() {
        return null;
    }

    default @Nullable UpdateChecker getUpdateChecker() {
        return null;
    }

    default Map<String, ConfigScreenFactory<?>> getProvidedConfigScreenFactories() {
        return Map.of();
    }

    default Map<String, UpdateChecker> getProvidedUpdateCheckers() {
        return Map.of();
    }

    default void attachModpackBadges(Consumer<String> consumer) {
    }
}
