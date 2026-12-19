package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.version.ReloadBands;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.Fields;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleReloadInstance;
import net.minecraft.util.Unit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class FontReload {
    private static final Logger LOGGER = LoggerFactory.getLogger(FontReload.class);

    private FontReload() {
    }

    static void reloadFonts(String why, Collection<String> closing) {
        Minecraft game = Minecraft.getInstance();
        PreparableReloadListener fonts = findFontManager();

        if (fonts == null || (GameHold.isHeldByStart() && !game.isSameThread())) {
            ResourceReload.run(why, closing);
            return;
        }
        LOGGER.info("[Hotwire] {}; the game makes its fonts again", why);
        long began = System.nanoTime();
        try {
            Executor applying = task -> game.execute(() -> Tripwire.expect(closing, task));
            SimpleReloadInstance.create(makePlain(OffPacks.leaveOut(game.getResourceManager())), List.of(fonts),
                    ReloadBands.getGameWorkers(),
                    applying, CompletableFuture.completedFuture(Unit.INSTANCE),
                            false).done().get(ResourceReload.WAIT.toMillis(),
                    TimeUnit.MILLISECONDS);
            LOGGER.info("[Hotwire] the fonts were made again in {} ms", (System.nanoTime() - began) / 1_000_000);
            Minecraft.getInstance().execute(ResourceReload::layOutChat);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the fonts could not be made again ({}); the game reloads its resources", why, e);
            ResourceReload.run(why);
        }
    }

    private static ResourceManager makePlain(ResourceManager resources) {
        return (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(),
                new Class<?>[] {ResourceManager.class}, (proxy, method, args) -> {
                    try {
                        return method.invoke(resources, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    static @Nullable FontManager findFontManager() {
        Minecraft game = Minecraft.getInstance();
        for (FieldSlots.Slot field : Fields.getDeclared(Minecraft.class)) {
            try {
                if (FontManager.class.isAssignableFrom(field.getType()) && field.get(game) instanceof FontManager one) {
                    return one;
                }
            } catch (IllegalAccessException e) {
            }
        }
        return null;
    }
}
