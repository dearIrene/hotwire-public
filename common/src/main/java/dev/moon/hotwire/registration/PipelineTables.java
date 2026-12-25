package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.redefine.StaticRecomputation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PipelineTables {
    private static final Logger LOGGER = LoggerFactory.getLogger(PipelineTables.class);

    private static volatile Supplier<@Nullable Class<?>> pipeline = () -> null;

    private PipelineTables() {
    }

    public static void setPipeline(Supplier<@Nullable Class<?>> type) {
        pipeline = type;
    }

    public static Runnable findFor(ClassRebuilder rebuilder, Collection<String> patched, Collection<String> mods) {
        Class<?> type = pipeline.get();
        List<Runnable> found = new ArrayList<>();
        for (String target : type == null ? List.<String>of() : patched) {
            Class<?> owner = rebuilder.findLoaded(target);
            if (owner == null || !FieldSlots.isSetUp(owner)) {
                continue;
            }
            List<FieldSlots.Slot> kept = Fields.getReferenceFields(owner, true).stream()
                    .filter(field -> findTable(field, type) != null).toList();
            byte[] running = kept.isEmpty() ? null : readRunning(rebuilder, owner);
            if (running == null) {
                continue;
            }
            Set<String> tables = new HashSet<>();
            mods.forEach(mod -> tables.addAll(StaticRecomputation.findCachesMadeThrough(running, mod)));
            kept.stream().filter(field -> tables.contains(field.getName()))
                    .forEach(field -> found.add(() -> empty(owner, field, type, mods)));
        }
        return () -> found.forEach(Runnable::run);
    }

    private static void empty(Class<?> owner, FieldSlots.Slot field, Class<?> type, Collection<String> mods) {
        Map<?, ?> table = findTable(field, type);
        if (table != null) {
            LOGGER.info("[Hotwire] {}.{} emptied of {} pipelines made with or without {}", owner.getName(),
                    field.getName(), table.size(), mods);
            table.clear();
        }
    }

    private static byte @Nullable [] readRunning(ClassRebuilder rebuilder, Class<?> owner) {
        byte[] known = rebuilder.getLoadedBytes().findKnown(owner);
        if (known != null) {
            return known;
        }
        try {
            return rebuilder.getLoadedBytes().readCurrent(List.of(owner)).get(Type.getInternalName(owner));
        } catch (RebuildException e) {
            LOGGER.warn("[Hotwire] {} can't be read for the pipelines it keeps", owner.getName(), e);
            return null;
        }
    }

    private static @Nullable Map<?, ?> findTable(FieldSlots.Slot field, Class<?> type) {
        try {
            return Map.class.isAssignableFrom(field.getType()) && field.get(null) instanceof Map<?, ?> table
                    && !table.isEmpty() && table.values().stream().allMatch(one -> isPipelines(one, type)) ? table
                    : null;
        } catch (IllegalAccessException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isPipelines(@Nullable Object value, Class<?> type) {
        if (value == null || type.isInstance(value)) {
            return value != null;
        }
        for (FieldSlots.Slot field : Fields.getReferenceFields(value.getClass(), false)) {
            try {
                Object held = field.get(value);
                if (type.isInstance(held) || (held instanceof Map<?, ?> map
                        && map.values().stream().anyMatch(type::isInstance))
                        || (held instanceof Collection<?> all && all.stream().anyMatch(type::isInstance))
                        || (held instanceof Object[] array && Arrays.stream(array).anyMatch(type::isInstance))) {
                    return true;
                }
            } catch (IllegalAccessException e) {
            }
        }
        return false;
    }
}
