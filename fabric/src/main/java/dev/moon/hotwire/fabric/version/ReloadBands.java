package dev.moon.hotwire.fabric.version;

import java.util.List;
import java.util.concurrent.Executor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import org.jspecify.annotations.Nullable;
//? if >=1.21.5 && <26.1 {
/*import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlProgram;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
*///?}
//? if >=26.3 {
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.reflect.Field;
import net.minecraft.client.renderer.GameRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//?}
//? if >=1.21.11 {
import net.minecraft.util.Util;
//?} else {
/*import net.minecraft.Util;
*///?}
//? if <1.21.9 {
/*import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.resources.model.ModelManager;
*///?}
//? if >=26.4 {
/*import net.minecraft.client.renderer.pipeline.RenderPipelines;
*///?} else if >=1.21.5 {
import net.minecraft.client.renderer.RenderPipelines;
//?}
//? if >=1.21.5 {
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ShaderManager;
//?} else if >=1.21.2 {
/*import net.minecraft.client.renderer.CompiledShaderProgram;
import net.minecraft.client.renderer.CoreShaders;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.client.renderer.ShaderProgram;
import net.minecraft.client.renderer.ShaderProgramConfig;
*///?}

public final class ReloadBands {
    //? if >=26.3 {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReloadBands.class);

    private static @Nullable PipelineCache liveFallback;
    //?}

    //? if >=1.21.9 {
    public static final List<Class<?>> HEAVY_LISTENERS = List.of(SoundManager.class, FontManager.class,
            LanguageManager.class, TextureManager.class);
    //?} else {
    /*public static final List<Class<?>> HEAVY_LISTENERS = List.of(ModelManager.class, SoundManager.class,
            FontManager.class, LanguageManager.class, TextureManager.class, LevelRenderer.class);
    *///?}

    public static Executor getGameWorkers() {
        return Util.backgroundExecutor();
    }

    //? if >=1.21.5 {
    public static final List<Class<?>> SHADER_SOURCES = List.of(ShaderManager.class, ShaderDefines.class,
            RenderPipelines.class);
    public static final boolean SHADERS_READ_LATE = true;
    //?} else if >=1.21.2 {
    /*public static final List<Class<?>> SHADER_SOURCES = List.of(ShaderManager.class, ShaderDefines.class,
            ShaderProgram.class, CompiledShaderProgram.class, CoreShaders.class, ShaderProgramConfig.class);
    public static final boolean SHADERS_READ_LATE = false;
    *///?} else {
    /*public static final List<Class<?>> SHADER_SOURCES = List.of();
    public static final boolean SHADERS_READ_LATE = false;
    *///?}

    //? if >=1.21.5 && <26.1 {
    /*public static final List<Class<?>> SHADER_COMPILERS = List.of(GlDevice.class, GlProgram.class,
            GlRenderPipeline.class, GlShaderModule.class, GlslPreprocessor.class);
    *///?} else {
    public static final List<Class<?>> SHADER_COMPILERS = List.of();
    //?}

    private ReloadBands() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static void readShadersFromOpenPacks(Minecraft game) {
        //? if >=26.3 {
        try {
            Field place = RenderSystem.class.getDeclaredField("fallbackPipelineCache");
            place.setAccessible(true);
            PipelineCache before = (PipelineCache) place.get(null);

            place.set(null, null);
            try {
                GameRenderer.preloadUiShader(game.getResourceManager());
            } catch (RuntimeException e) {
                LOGGER.warn("[Hotwire] the shaders of the packs open now are not read for a first draw: {}",
                        e.toString());
            }
            PipelineCache made = (PipelineCache) place.get(null);
            if (made == null) {
                place.set(null, before);
                return;
            }
            if (before != null && before == liveFallback) {
                before.close();
            }
            liveFallback = made;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the shaders of the packs open now are not read for a first draw: {}", e.toString());
        }
        //?}
    }

    public static @Nullable PreparableReloadListener findShaderListener(Minecraft game) {
        //? if >=1.21.2 {
        return game.getShaderManager();
        //?} else {
        /*return null;
        *///?}
    }
}
