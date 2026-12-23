package dev.moon.hotwire.fabric.version;

import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
//? if >=1.21.5 {
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.InactiveProfiler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//?}
//? if >=26.3 {
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
//?}
//? if >=26.4 {
/*import com.mojang.blaze3d.pipeline.PipelineBuilder;
*///?} else if >=26.3 {
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
//?}

public final class ShaderTexts {
    //? if >=1.21.5 {
    private static final Logger LOGGER = LoggerFactory.getLogger(ShaderTexts.class);

    private final ShaderManager.Configs compiled;
    private final Map<Object, @Nullable Object> given;

    private ShaderTexts(ShaderManager.Configs compiled, Map<Object, @Nullable Object> given) {
        this.compiled = compiled;
        this.given = given;
    }
    //?} else {
    /*private ShaderTexts() {
    }
    *///?}

    public static @Nullable ShaderTexts read(Minecraft game) {
        //? if >=1.21.5 {
        try {
            ShaderManager manager = game.getShaderManager();
            ShaderManager.Configs compiled = findCompiled(manager);
            return compiled == null ? null : new ShaderTexts(compiled, askEach(manager, compiled));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] the texts of the game's shaders cannot be told: {}", e.toString());
            return null;
        }
        //?} else {
        /*return null;
        *///?}
    }

    @SuppressWarnings("ReferenceEquality")
    public boolean follow(Minecraft game) {
        //? if >=1.21.5 {
        long began = System.nanoTime();
        try {
            ShaderManager manager = game.getShaderManager();
            if (findCompiled(manager) != this.compiled) {
                return false;
            }
            ShaderManager.Configs now = load(manager, game.getResourceManager());
            int compiledAgain = 0;
            //? if >=26.3 {
            boolean used = false;
            try {
                Set<Object> changed = findChanged(this.given, askEach(manager, now));
                if (!now.postChains().equals(this.compiled.postChains())) {
                    return false;
                }
                if (!changed.isEmpty()) {
                    used = true;
                    compiledAgain = compileOf(changed, now);
                }
            } finally {
                if (!used) {
                    now.close();
                }
            }
            //?} else {
            /*if (!now.equals(this.compiled) || !askEach(manager, this.compiled).equals(this.given)) {
                return false;
            }
            *///?}
            if (compiledAgain < 0) {
                return false;
            }
            LOGGER.info("[Hotwire] the game's shaders read as before without the off mods, but {} pipelines' that were"
                    + " compiled again: {} ms", compiledAgain, (System.nanoTime() - began) / 1_000_000);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] the texts of the game's shaders cannot be told: {}", e.toString());
            return false;
        }
        //?} else {
        /*return false;
        *///?}
    }

    //? if >=26.3 {
    private static Set<Object> findChanged(Map<Object, @Nullable Object> before, Map<Object, @Nullable Object> now)
            throws ReflectiveOperationException {
        Set<Object> keys = new HashSet<>(before.keySet());
        keys.addAll(now.keySet());
        Set<Object> changed = new HashSet<>();
        for (Object key : keys) {
            if (!Objects.equals(before.get(key), now.get(key))) {
                Method name = key.getClass().getRecordComponents()[0].getAccessor();
                name.setAccessible(true);
                changed.add(name.invoke(key));
            }
        }
        return changed;
    }

    private static int compileOf(Set<Object> changed, ShaderManager.Configs texts) throws ReflectiveOperationException {
        PipelineCache old = (PipelineCache) read(RenderSystem.class, "currentPipelineCache", null);
        //? if >=26.4 {
        /*PipelineCache made = new PipelineCache(
                (PipelineBuilder) read(PipelineCache.class, "pipelineBuilder", old), texts);
        List<PipelineCache.Key> again = new ArrayList<>();
        @SuppressWarnings("unchecked") // the game's own field, declared so
        Map<PipelineCache.Key, CompiledRenderPipeline> kept =
                (Map<PipelineCache.Key, CompiledRenderPipeline>) read(PipelineCache.class, "cache", old);
        *///?} else {
        PipelineCache made = new PipelineCache((GpuDevice) read(PipelineCache.class, "device", old), texts);
        List<RenderPipeline> again = new ArrayList<>();
        @SuppressWarnings("unchecked")
        Map<RenderPipeline, CompiledRenderPipeline> kept =
                (Map<RenderPipeline, CompiledRenderPipeline>) read(PipelineCache.class, "cache", old);
        //?}
        kept.forEach((key, program) -> {
            //? if >=26.4 {
            /*boolean stays = Collections.disjoint(key.pipeline().getShaders().values(), changed);
            *///?} else {
            boolean stays = Collections.disjoint(key.getShaders().values(), changed);
            //?}
            if (stays) {
                made.insert(key, program);
            } else {
                again.add(key);
            }
        });

        kept.keySet().retainAll(again);
        RenderSystem.setCurrentPipelineCache(made);
        old.close();
        boolean whole = true;
        for (var key : again) {
            whole &= made.get(key) != null;
        }
        return whole ? again.size() : -1;
    }

    private static Object read(Class<?> type, String name, @Nullable Object of) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return Objects.requireNonNull(field.get(of), name);
    }
    //?}

    //? if >=1.21.5 {
    private static ShaderManager.@Nullable Configs findCompiled(ShaderManager manager) throws IllegalAccessException {
        for (Field cache : ShaderManager.class.getDeclaredFields()) {
            if (Modifier.isStatic(cache.getModifiers()) || cache.getType().getNestHost() != ShaderManager.class) {
                continue;
            }
            cache.setAccessible(true);
            Object held = cache.get(manager);
            for (Field field : cache.getType().getDeclaredFields()) {
                if (held != null && field.getType() == ShaderManager.Configs.class) {
                    field.setAccessible(true);
                    return (ShaderManager.Configs) field.get(held);
                }
            }
        }
        return null;
    }

    private static ShaderManager.Configs load(ShaderManager manager, ResourceManager packs)
            throws ReflectiveOperationException {
        for (Method method : ShaderManager.class.getDeclaredMethods()) {
            Class<?>[] takes = method.getParameterTypes();
            if (method.getReturnType() == ShaderManager.Configs.class && method.getName().indexOf('$') < 0
                    && takes.length > 0 && takes[0] == ResourceManager.class) {
                method.setAccessible(true);
                return (ShaderManager.Configs) (takes.length == 1 ? method.invoke(manager, packs)
                        : method.invoke(manager, packs, InactiveProfiler.INSTANCE));
            }
        }
        throw new NoSuchMethodException("the shader manager's read of its shaders");
    }

    private static Map<Object, @Nullable Object> askEach(ShaderManager manager, ShaderManager.Configs of)
            throws ReflectiveOperationException {
        Map<Object, @Nullable Object> given = new HashMap<>();
        Method ask = null;
        RecordComponent[] parts = null;
        for (Object key : of.shaderSources().keySet()) {
            if (ask == null || parts == null) {
                parts = key.getClass().getRecordComponents();
                for (RecordComponent part : parts) {
                    part.getAccessor().setAccessible(true);
                }
                ask = findAsk(parts);
            }
            given.put(key, ask.invoke(ask.getDeclaringClass() == ShaderManager.class ? manager : of,
                    parts[0].getAccessor().invoke(key), parts[1].getAccessor().invoke(key)));
        }
        return given;
    }

    private static Method findAsk(RecordComponent[] parts) throws NoSuchMethodException {
        for (Class<?> type : List.of(ShaderManager.Configs.class, ShaderManager.class)) {
            for (Method method : type.getDeclaredMethods()) {
                Class<?>[] takes = method.getParameterTypes();
                if (method.getReturnType() == String.class && method.getName().indexOf('$') < 0
                        && takes.length == 2 && parts.length == 2 && takes[0] == parts[0].getType()
                        && takes[1] == parts[1].getType()) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new NoSuchMethodException("the shader manager's answer for one shader");
    }
    //?}
}
