package dev.moon.hotwire.fabric.version;

import java.util.Set;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
//? if >=1.21.5 {
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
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
import java.nio.ByteBuffer;
import java.util.Collections;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.ShadercIncludeResult;
//?}
//? if >=26.4 {
/*import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
*///?} else if >=26.3 {
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
//?} else if >=26.1 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
*///?} else if >=1.21.5 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
*///?}

public final class ShaderTexts {
    //? if >=1.21.5 {
    private static final Logger LOGGER = LoggerFactory.getLogger(ShaderTexts.class);

    private final ShaderManager.Configs compiled;
    private final Map<Object, @Nullable Object> given;

    private final IdentityHashMap<RenderPipeline, Map<String, @Nullable Object>> described;

    private ShaderTexts(ShaderManager.Configs compiled, Map<Object, @Nullable Object> given,
            IdentityHashMap<RenderPipeline, Map<String, @Nullable Object>> described) {
        this.compiled = compiled;
        this.given = given;
        this.described = described;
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
            if (compiled == null) {
                return null;
            }
            IdentityHashMap<RenderPipeline, Map<String, @Nullable Object>> described = new IdentityHashMap<>();
            for (RenderPipeline pipeline : findPipelines()) {
                described.put(pipeline, describe(pipeline));
            }
            return new ShaderTexts(compiled, askEach(manager, compiled), described);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] the texts of the game's shaders cannot be told: {}", e.toString());
            return null;
        }
        //?} else {
        /*return null;
        *///?}
    }

    @SuppressWarnings("ReferenceEquality")
    public boolean follow(Minecraft game, Set<String> off) {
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
                Set<Object> changed = this.findChanged(manager, now);
                if (changed == null) {
                    return false;
                }
                if (!changed.isEmpty()) {
                    used = true;
                    compiledAgain = compileOf(changed, now, off);
                    setCompiled(manager, now);
                }
            } finally {
                if (!used) {
                    now.close();
                }
            }
            //?} else {
            /*Set<Object> changed = this.findChanged(manager, now);
            if (changed == null || (!changed.isEmpty() && !this.isInNoProgram(changed))) {
                return false;
            }
            if (!changed.isEmpty()) {
                setCompiled(manager, now);
            }
            *///?}
            if (compiledAgain < 0) {
                return false;
            }
            LOGGER.info("[Hotwire] the game's shaders were kept, {} pipelines compiled again, in {} ms", compiledAgain,
                    (System.nanoTime() - began) / 1_000_000);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] the texts of the game's shaders cannot be told: {}", e.toString());
            return false;
        }
        //?} else {
        /*return false;
        *///?}
    }

    //? if >=1.21.5 {
    private @Nullable Set<Object> findChanged(ShaderManager manager, ShaderManager.Configs now)
            throws ReflectiveOperationException {
        if (!this.compiled.postChains().entrySet().containsAll(now.postChains().entrySet())) {
            return null;
        }
        //? if >=26.3 {
        for (var include : now.includeSources().entrySet()) {
            var before = this.compiled.includeSources().get(include.getKey());
            if (before != null && !readInclude(before.includeResultPtr()).equals(
                    readInclude(include.getValue().includeResultPtr()))) {
                return null;
            }
        }
        //?}
        Set<Object> changed = new HashSet<>();

        for (RenderPipeline pipeline : findPipelines()) {
            if (!describe(pipeline).equals(this.described.get(pipeline))) {
                changed.add(pipeline);
            }
        }
        for (Map.Entry<Object, @Nullable Object> one : askEach(manager, now).entrySet()) {
            if (!Objects.equals(this.given.get(one.getKey()), one.getValue()) || !Objects.equals(
                    this.compiled.shaderSources().get(one.getKey()), now.shaderSources().get(one.getKey()))) {
                Method name = one.getKey().getClass().getRecordComponents()[0].getAccessor();
                name.setAccessible(true);
                changed.add(name.invoke(one.getKey()));
            }
        }
        return changed;
    }
    //?}

    //? if >=1.21.5 && <26.3 {
    /*// Whether the changed are shaders alone, none of them known before or named by a pipeline in use: an added mod's
    private boolean isInNoProgram(Set<Object> changed) throws ReflectiveOperationException {
        for (RenderPipeline pipeline : findPipelines()) {
            if (changed.contains(pipeline) || changed.contains(pipeline.getVertexShader())
                    || changed.contains(pipeline.getFragmentShader())) {
                return false;
            }
        }
        for (Object key : this.given.keySet()) {
            Method name = key.getClass().getRecordComponents()[0].getAccessor();
            name.setAccessible(true);
            if (changed.contains(name.invoke(key))) {
                return false;
            }
        }
        return true;
    }
    *///?}

    //? if >=26.3 {
    private static ByteBuffer readInclude(long include) {
        ShadercIncludeResult result = ShadercIncludeResult.create(include);
        return MemoryUtil.memByteBuffer(MemoryUtil.memGetAddress(include + ShadercIncludeResult.CONTENT),
                Math.toIntExact(result.content_length()));
    }

    private static int compileOf(Set<Object> changed, ShaderManager.Configs texts, Set<String> off)
            throws ReflectiveOperationException {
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
            /*boolean stays = !changed.contains(key.pipeline())
                    && Collections.disjoint(key.pipeline().getShaders().values(), changed);
            *///?} else {
            boolean stays = !changed.contains(key) && Collections.disjoint(key.getShaders().values(), changed);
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
            whole &= isOf(off, findPipeline(key)) || made.get(key) != null;
        }
        return whole ? again.size() : -1;
    }
    //?}

    //? if >=26.1 {
    private static Object read(Class<?> type, String name, @Nullable Object of) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return Objects.requireNonNull(field.get(of), name);
    }
    //?}

    public static Runnable hideProgramsOf(Set<String> namespaces) {
        //? if >=1.21.5 {
        try {
            Map<Object, @Nullable Object> kept = findPrograms();
            List<Runnable> back = new ArrayList<>();
            for (Iterator<Map.Entry<Object, @Nullable Object>> each = kept.entrySet().iterator(); each.hasNext();) {
                Map.Entry<Object, @Nullable Object> one = each.next();
                Object key = one.getKey();
                Object program = one.getValue();
                if (isOf(namespaces, findPipeline(key))) {
                    each.remove();
                    back.add(() -> kept.put(key, program));
                }
            }
            return () -> back.forEach(Runnable::run);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] the off mods' own programs cannot be told from the game's: {}", e.toString());
        }
        //?}
        return () -> { };
    }

    //? if >=1.21.5 {
    private static boolean isOf(Set<String> namespaces, RenderPipeline pipeline) {
        //? if >=26.3 {
        return namespaces.contains(pipeline.getLocation().getNamespace()) || pipeline.getShaders().values().stream()
                .anyMatch(shader -> namespaces.contains(shader.getNamespace()));
        //?} else {
        /*return namespaces.contains(pipeline.getLocation().getNamespace())
                || namespaces.contains(pipeline.getVertexShader().getNamespace())
                || namespaces.contains(pipeline.getFragmentShader().getNamespace());
        *///?}
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, @Nullable Object> findPrograms() throws ReflectiveOperationException {
        //? if >=26.3 {
        return (Map<Object, @Nullable Object>) read(PipelineCache.class, "cache",
                read(RenderSystem.class, "currentPipelineCache", null));
        //?} else if >=26.1 {
        /*return (Map<Object, @Nullable Object>) findCache(read(GpuDevice.class, "backend", RenderSystem.getDevice()));
        *///?} else {
        /*return (Map<Object, @Nullable Object>) findCache(RenderSystem.getDevice());
        *///?}
    }

    private static RenderPipeline findPipeline(Object key) {
        //? if >=26.4 {
        /*return ((PipelineCache.Key) key).pipeline();
        *///?} else {
        return (RenderPipeline) key;
        //?}
    }

    private static List<RenderPipeline> findPipelines() throws ReflectiveOperationException {
        return findPrograms().keySet().stream().map(ShaderTexts::findPipeline).toList();
    }

    //? if <26.3 {
    /*private static Map<?, ?> findCache(Object device) throws ReflectiveOperationException {
        for (Field field : device.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && Map.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                if (field.get(device) instanceof Map<?, ?> map && !map.isEmpty()
                        && map.keySet().iterator().next() instanceof RenderPipeline) {
                    return map;
                }
            }
        }
        throw new NoSuchFieldException("the programs of " + device.getClass().getName());
    }
    *///?}

    private static Map<String, @Nullable Object> describe(Object one) throws ReflectiveOperationException {
        Map<String, @Nullable Object> answers = new TreeMap<>();
        for (Method method : one.getClass().getDeclaredMethods()) {
            String name = method.getName();
            if (Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers())
                    && method.getParameterCount() == 0 && (name.startsWith("get") || name.startsWith("is"))
                    && name.indexOf('$') < 0) {
                answers.put(name, describeAnswer(method.invoke(one)));
            }
        }
        return answers;
    }

    private static @Nullable Object describeAnswer(@Nullable Object answer) throws ReflectiveOperationException {
        if (answer instanceof VertexFormat) {
            return describe(answer);
        }
        if (answer instanceof Object[] many) {
            return describeAnswer(Arrays.asList(many));
        }
        if (answer instanceof List<?> many) {
            List<@Nullable Object> each = new ArrayList<>();
            for (Object of : many) {
                each.add(describeAnswer(of));
            }
            return each;
        }
        return answer;
    }

    private static ShaderManager.@Nullable Configs findCompiled(ShaderManager manager)
            throws ReflectiveOperationException {
        Object held = findCacheField().get(manager);
        Field configs = held == null ? null : findConfigs(held.getClass());
        return configs == null ? null : (ShaderManager.Configs) configs.get(held);
    }

    private static void setCompiled(ShaderManager manager, ShaderManager.Configs texts)
            throws ReflectiveOperationException {
        Field cache = findCacheField();
        Constructor<?> maker = cache.getType().getDeclaredConstructor(ShaderManager.class, ShaderManager.Configs.class);
        maker.setAccessible(true);
        Object old = cache.get(manager);
        cache.set(manager, maker.newInstance(manager, texts));
        if (old instanceof AutoCloseable closed) {
            try {
                closed.close();
            } catch (Exception e) {
                LOGGER.info("[Hotwire] the post effects of the texts before could not be closed: {}", e.toString());
            }
        }
    }

    private static Field findCacheField() throws NoSuchFieldException {
        for (Field cache : ShaderManager.class.getDeclaredFields()) {
            if (!Modifier.isStatic(cache.getModifiers()) && cache.getType().getNestHost() == ShaderManager.class
                    && findConfigs(cache.getType()) != null) {
                cache.setAccessible(true);
                return cache;
            }
        }
        throw new NoSuchFieldException("the shader manager's cache");
    }

    private static @Nullable Field findConfigs(Class<?> cache) {
        for (Field field : cache.getDeclaredFields()) {
            if (field.getType() == ShaderManager.Configs.class) {
                field.setAccessible(true);
                return field;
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
