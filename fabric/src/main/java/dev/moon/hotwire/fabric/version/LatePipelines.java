package dev.moon.hotwire.fabric.version;

import java.util.Collection;
//? if >=26.3 {
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
//? if >=26.4 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
*///?} else {
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderPipelines;
//?}
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//?}

public final class LatePipelines {
    //? if >=26.3 {
    private static final Logger LOGGER = LoggerFactory.getLogger(LatePipelines.class);

    private static final Set<String> PARTS = Set.of("shaders", "shaderDefines", "bindGroupLayouts",
            "depthStencilState", "polygonMode", "cull", "colorTargetStates", "vertexFormatPerBuffer",
            "primitiveTopology", "pushConstantSize");

    private static final IdentityHashMap<RenderPipeline, RenderPipeline> WERE = new IdentityHashMap<>();
    //?}

    private LatePipelines() {
    }

    public static boolean isBuilderIn(Collection<String> rebuilt) {
        return rebuilt.stream().anyMatch(name -> name.endsWith("/pipeline/RenderPipeline$Builder"));
    }

    public static void follow() {
        //? if >=26.3 {
        try {
            Set<RenderPipeline> pipelines = Collections.newSetFromMap(new IdentityHashMap<>());
            for (FieldSlots.Slot field : Fields.getDeclared(RenderPipelines.class)) {
                Object held = field.isStatic() ? field.get(null) : null;
                for (Object one : held instanceof Map<?, ?> map ? map.values() : Collections.singleton(held)) {
                    if (one instanceof RenderPipeline pipeline) {
                        pipelines.add(pipeline);
                    }
                }
            }
            int changed = 0;
            for (RenderPipeline pipeline : pipelines) {
                RenderPipeline was = WERE.get(pipeline);
                RenderPipeline now = buildAgain(was == null ? pipeline : was);
                if (!isAlike(pipeline, now)) {
                    if (was == null) {
                        was = buildAgain(pipeline);
                        give(was, pipeline);
                        WERE.put(pipeline, was);
                    }
                    give(pipeline, now);
                    changed++;
                }
                if (was != null && isAlike(pipeline, was)) {
                    WERE.remove(pipeline);
                }
            }
            if (changed > 0) {
                LOGGER.info("[Hotwire] {} of the game's {} render pipelines follow the mods' changes to how they are"
                        + " built; {} differ from the game's own", changed, pipelines.size(), WERE.size());
            }
        } catch (IllegalAccessException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] the game's render pipelines stay as they were built", e);
        }
        //?}
    }

    //? if >=26.3 {
    private static RenderPipeline buildAgain(RenderPipeline of) {
        List<@Nullable ColorTargetState> colors = of.getColorTargetStates();
        return RenderPipeline.builder(new RenderPipeline.Snippet(of.getShaders(), Optional.of(of.getShaderDefines()),
                Optional.of(of.getBindGroupLayouts()), colors.toArray(ColorTargetState[]::new), colors.size(),
                Optional.ofNullable(of.getDepthStencilState()), Optional.of(of.getPolygonMode()),
                Optional.of(of.isCull()), of.getVertexFormatBindings().toArray(VertexFormat[]::new),
                Optional.of(of.getPrimitiveTopology()), of.pushConstantSize())).withLocation(of.getLocation()).build();
    }

    private static boolean isAlike(RenderPipeline one, RenderPipeline other) throws IllegalAccessException {
        for (FieldSlots.Slot part : findParts()) {
            boolean same = part.getName().equals("bindGroupLayouts")
                    ? Set.copyOf(one.getBindGroupLayouts()).equals(Set.copyOf(other.getBindGroupLayouts()))
                    : Objects.equals(part.get(one), part.get(other));
            if (!same) {
                return false;
            }
        }
        return true;
    }

    private static void give(RenderPipeline to, RenderPipeline from) throws IllegalAccessException {
        for (FieldSlots.Slot part : findParts()) {
            part.set(to, part.get(from));
        }
    }

    private static List<FieldSlots.Slot> findParts() {
        return Fields.getDeclared(RenderPipeline.class).stream()
                .filter(field -> !field.isStatic() && PARTS.contains(field.getName())).toList();
    }
    //?}
}
