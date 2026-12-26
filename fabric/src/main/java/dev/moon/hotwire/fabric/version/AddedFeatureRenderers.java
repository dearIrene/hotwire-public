package dev.moon.hotwire.fabric.version;

//? if >=26.2 {
import com.google.common.collect.MapMaker;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AddedFeatureRenderers {
    private static final Logger LOGGER = LoggerFactory.getLogger(AddedFeatureRenderers.class);
    private static final String REGISTRY = "net.fabricmc.fabric.impl.client.rendering.FeatureRendererRegistryImpl";

    private static final Set<Object> DISPATCHERS = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());

    private AddedFeatureRenderers() {
    }

    public static void noteDispatcher(Object made) {
        DISPATCHERS.add(made);
    }

    public static List<Object> listDispatchers() {
        return List.copyOf(DISPATCHERS);
    }

    public static @Nullable FeatureRenderer<?> make(Object type) {
        try {
            Field list = Class.forName(REGISTRY).getDeclaredField("featureRenderers");
            list.setAccessible(true);
            for (Object entry : (List<?>) list.get(null)) {
                if (entry == null) {
                    continue;
                }
                Method ofType = entry.getClass().getDeclaredMethod("type");
                ofType.setAccessible(true);
                if (type.equals(ofType.invoke(entry))) {
                    Method renderer = entry.getClass().getDeclaredMethod("renderer");
                    renderer.setAccessible(true);
                    return (FeatureRenderer<?>) ((Supplier<?>) renderer.invoke(entry)).get();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] Fabric's feature renderers could not be read for {}: {}", type, e.toString());
        }
        return null;
    }
}
//?} else {
/*import java.util.List;

public final class AddedFeatureRenderers {
    private AddedFeatureRenderers() {
    }

    public static List<Object> listDispatchers() {
        return List.of();
    }
}
*///?}
