package dev.moon.hotwire.fabric;

import com.google.gson.JsonParseException;
import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.fabric.mixin.core.client.resources.language.LanguageManagerAccessor;
import dev.moon.hotwire.fabric.version.Spellings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.channels.ClosedChannelException;
import java.nio.file.ClosedFileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.client.resources.language.LanguageInfo;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.locale.Language;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OffWords {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffWords.class);
    private static final String ENGLISH = "en_us";

    private OffWords() {
    }

    public static List<Resource> leaveOutOff(List<Resource> stack) {
        Set<String> off = LoaderModList.getHidden();
        if (off.isEmpty()) {
            return stack;
        }
        List<Resource> left = stack.stream().filter(resource -> !off.contains(resource.sourcePackId())).toList();
        return left.size() == stack.size() ? stack : left;
    }

    static boolean mayHaveWords(Collection<String> mods) {
        Map<String, ModContainer> hidden = LoaderModList.getHiddenContainers();
        return mods.stream().anyMatch(id -> {
            ModContainer mod = FabricLoader.getInstance().getModContainer(id).orElse(hidden.get(id));
            return mod == null || mayGiveWords(mod);
        });
    }

    private static boolean mayGiveWords(ModContainer mod) {
        return mod.getRootPaths().stream().anyMatch(OffWords::mayHoldWords)
                || mod.getContainedMods().stream().anyMatch(OffWords::mayGiveWords);
    }

    private static boolean mayHoldWords(Path root) {
        if (Files.isDirectory(root.resolve("resourcepacks"))) {
            return true;
        }
        Path assets = root.resolve("assets");
        if (!Files.isDirectory(assets)) {
            return false;
        }
        try (Stream<Path> spaces = Files.list(assets)) {
            return spaces.anyMatch(space -> Files.isDirectory(space.resolve("lang")));
        } catch (IOException | UncheckedIOException | ClosedFileSystemException e) {
            return true;
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static void loadAgain() {
        Minecraft game = Minecraft.getInstance();
        LanguageManager manager = game.getLanguageManager();
        ResourceManager resources;
        try {
            resources = OffPacks.leaveOut(game.getResourceManager());
        } catch (IllegalStateException e) {
            if (!isClosedPack(e)) {
                throw e;
            }

            LOGGER.info("[Hotwire] the language table is left to the reload under way: {}", e.toString());
            return;
        }
        Language was = Language.getInstance();
        long began = System.nanoTime();
        int asked = GAME_LOADS.get();
        CompletableFuture.supplyAsync(() -> load(manager, resources, asked)).thenAcceptAsync(made -> {
            if (made != null && Language.getInstance() == was) {
                Spellings.injectLanguage(made);
                ((LanguageManagerAccessor) manager).hotwire$getReloadCallback().accept(made);
                REPLACED.add(was);
                REPLACED.forEach(old -> handOver(old, made));
                LOGGER.info("[Hotwire] the language table was made again in {} ms, the game drawing",
                        (System.nanoTime() - began) / 1_000_000);
            } else if (made != null) {
                LOGGER.info("[Hotwire] the game made its own language table meanwhile, which stays ({} ms)",
                        (System.nanoTime() - began) / 1_000_000);
            }
        }, game).exceptionally(error -> {
            if (isClosedPack(error)) {
                LOGGER.info("[Hotwire] the language table is left to the reload under way: {}", error.toString());
            } else if (isMalformed(error)) {
                LOGGER.info("[Hotwire] the language table stays until the next reload: {}", error.toString());
            } else {
                LOGGER.warn("[Hotwire] the language table could not be made again", error);
            }
            return null;
        });
    }

    private static boolean isClosedPack(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if ((cause instanceof IllegalStateException && "zip file closed".equals(cause.getMessage()))
                    || cause instanceof ClosedChannelException || cause instanceof ClosedFileSystemException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMalformed(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof JsonParseException || cause instanceof IOException) {
                return true;
            }
        }
        return false;
    }

    private static final ReentrantLock LOADING = new ReentrantLock();

    private static final AtomicInteger GAME_LOADS = new AtomicInteger();

    private static final Set<Language> REPLACED = Collections.newSetFromMap(new WeakHashMap<>());

    @SuppressWarnings("ReferenceEquality")
    private static void handOver(Language old, Language made) {
        if (old == made || old.getClass() != made.getClass()) {
            return;
        }
        for (Field field : old.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || !Map.class.isAssignableFrom(field.getType())) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object now = field.get(made);
                if (now != null && field.get(old) != now) {
                    field.set(old, now);
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.debug("[Hotwire] a replaced language table keeps its {}: {}", field.getName(), e.toString());
            }
        }
    }

    public static boolean lockForGameLoad() {
        boolean locked = false;
        try {
            locked = LOADING.tryLock(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        GAME_LOADS.incrementAndGet();
        if (!locked) {
            LOGGER.warn("[Hotwire] the game's language load did not wait longer for the switch's own");
        }
        return locked;
    }

    public static void unlockAfterGameLoad(boolean locked) {
        if (locked) {
            LOADING.unlock();
        }
    }

    private static @Nullable ClientLanguage load(LanguageManager manager, ResourceManager resources, int asked) {
        String chosen = manager.getSelected();
        List<String> codes = new ArrayList<>(2);
        codes.add(ENGLISH);
        boolean bidirectional = false;
        if (!chosen.equals(ENGLISH)) {
            LanguageInfo info = manager.getLanguage(chosen);
            if (info != null) {
                codes.add(chosen);
                bidirectional = info.bidirectional();
            }
        }

        long waitFrom = System.nanoTime();
        LOADING.lock();
        try {
            long waited = (System.nanoTime() - waitFrom) / 1_000_000;
            if (waited >= 100) {
                LOGGER.info("[Hotwire] the language load waited {} ms for another to end", waited);
            }
            if (GAME_LOADS.get() != asked) {
                LOGGER.info("[Hotwire] the language table is left to the game's own load, begun since the switch");
                return null;
            }
            return ClientLanguage.loadFrom(resources, codes, bidirectional);
        } finally {
            LOADING.unlock();
        }
    }
}
