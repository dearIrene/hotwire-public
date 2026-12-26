package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.fabric.version.ReloadBands;
import dev.moon.hotwire.fabric.version.ShaderTexts;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.SimpleReloadInstance;
import net.minecraft.util.Unit;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ShaderPrograms {
    private static final Logger LOGGER = LoggerFactory.getLogger(ShaderPrograms.class);

    private static boolean madeThisSwitch;

    private static @Nullable Boolean changedThisSwitch;

    private static @Nullable ShaderTexts textsBefore;

    private static final Set<String> GAME_SOURCES = ReloadBands.SHADER_SOURCES.stream()
            .map(type -> Type.getInternalName(type)).collect(Collectors.toUnmodifiableSet());

    private static final Set<String> GAME_COMPILERS = ReloadBands.SHADER_COMPILERS.stream()
            .map(type -> Type.getInternalName(type)).collect(Collectors.toUnmodifiableSet());

    private static final Set<String> GIVERS = Set.of("RenderPipeline", "VertexFormat", "VertexFormatElement",
            "DefaultVertexFormat");

    private static final List<String> COMPILE_WORDS = List.of("Pipeline", "Shader", "Program", "Glsl", "SPIRV",
            "Preprocessor", "VertexFormat", "Device", "GlStateManager");

    private ShaderPrograms() {
    }

    static boolean isChangedBy(Collection<String> patched) {
        boolean changed = patched.stream().anyMatch(ShaderPrograms::isCompiledFrom);
        changedThisSwitch = changed;
        return changed;
    }

    static void readTextsBefore(Collection<String> patched) {
        textsBefore = isBeforeCompilers(patched) ? ShaderTexts.read(Minecraft.getInstance()) : null;
    }

    private static boolean isBeforeCompilers(Collection<String> patched) {
        List<String> compiledFrom = patched.stream().filter(ShaderPrograms::isCompiledFrom).toList();
        return !compiledFrom.isEmpty() && compiledFrom.stream().map(ShaderPrograms::findOutermost)
                .allMatch(type -> GAME_SOURCES.contains(type)
                        || GIVERS.contains(type.substring(type.lastIndexOf('/') + 1)))
                && patched.stream().map(ShaderPrograms::findOutermost).noneMatch(GAME_COMPILERS::contains);
    }

    private static String findOutermost(String name) {
        int nest = name.indexOf('$');
        return nest < 0 ? name : name.substring(0, nest);
    }

    static boolean followTexts(Collection<String> patched) {
        ShaderTexts before = textsBefore;
        if (before == null || !isBeforeCompilers(patched)
                || !before.follow(Minecraft.getInstance(), findOffNamespaces())) {
            return false;
        }
        changedThisSwitch = false;
        return true;
    }

    private static boolean isCompiledFrom(String name) {
        if (GAME_SOURCES.contains(findOutermost(name))) {
            return true;
        }
        if (!name.startsWith("com/mojang/blaze3d/") && !name.startsWith("com/mojang/renderpearl/")) {
            return false;
        }
        String simple = name.substring(name.lastIndexOf('/') + 1);
        return name.contains("/shaders/") || COMPILE_WORDS.stream().anyMatch(simple::contains);
    }

    static void forget() {
        madeThisSwitch = false;
        changedThisSwitch = null;
        textsBefore = null;
    }

    static void compileAgain(Minecraft game) {
        if (madeThisSwitch || Boolean.FALSE.equals(changedThisSwitch)) {
            return;
        }
        madeThisSwitch = true;
        compile(game, "without the off mods");
    }

    private static Set<String> findOffNamespaces() {
        return GameParts.getPacks().findOwnNamespaces(LoaderModList.getHidden());
    }

    static boolean followAdded(Minecraft game, Collection<String> patched) {
        if (patched.stream().anyMatch(name -> isCompiledFrom(name) || GAME_COMPILERS.contains(findOutermost(name)))) {
            return false;
        }
        ShaderTexts texts = ShaderTexts.read(game);
        return texts != null && texts.follow(game, findOffNamespaces());
    }

    static boolean compileWithAdded(Minecraft game) {
        return compile(game, "with the added mods'");
    }

    private static boolean compile(Minecraft game, String how) {
        PreparableReloadListener shaders = ReloadBands.findShaderListener(game);
        if (shaders == null) {
            LOGGER.debug("[Hotwire] the shaders of {} are compiled again by the reload after the hold", game);
            return false;
        }

        if (!Flags.SHADERS_AGAIN) {
            return false;
        }
        long began = System.nanoTime();
        try {
            Runnable putBack = ShaderTexts.hideProgramsOf(findOffNamespaces());
            ReloadInstance compiled;
            try {
                compiled = SimpleReloadInstance.create(game.getResourceManager(),
                        List.of(shaders), ReloadBands.getGameWorkers(), game,
                        CompletableFuture.completedFuture(Unit.INSTANCE), false);
            } finally {
                putBack.run();
            }
            ResourceReload.awaitWhilePaused(game, compiled::isDone);
            Throwable failure = compiled.isDone() ? ReloadFailures.findFailure(compiled) : null;
            if (failure != null || !compiled.isDone()) {
                LOGGER.info("[Hotwire] the game's shaders were not compiled again under the hold; the reload after"
                        + " it compiles them: {}", failure == null ? "it did not end" : failure.toString());
                return false;
            }
            LOGGER.info("[Hotwire] the game's shaders were compiled again {} in {} ms", how,
                    (System.nanoTime() - began) / 1_000_000);
            return true;
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] the game's shaders were not compiled again under the hold; the reload after it"
                    + " compiles them", e);
            return false;
        }
    }
}
