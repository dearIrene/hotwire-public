package dev.moon.hotwire.fabric.registration;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;

public final class RegisteredContent {
    private static Set<Object> found = Set.of();
    private static long foundAt = -1;

    private RegisteredContent() {
    }

    public static long findSizes() {
        long size = BuiltInRegistries.REGISTRY.size() * 31L + ContentRemovals.getChanges();
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            size = size * 31 + registry.size();
        }
        return size;
    }

    public static synchronized Set<Object> find() {
        long size = findSizes();
        if (size == foundAt) {
            return found;
        }

        int expected = 0;
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            expected += registry.size() * 2;
        }
        for (Block block : BuiltInRegistries.BLOCK) {
            expected += block.getStateDefinition().getPossibleStates().size();
        }
        Set<Object> registered = Collections.newSetFromMap(new IdentityHashMap<>(expected));
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            addAll(registry, registered);
        }
        found = Collections.unmodifiableSet(registered);
        foundAt = size;
        return found;
    }

    private static <T> void addAll(Registry<T> registry, Set<Object> registered) {
        for (T value : registry) {
            registered.add(value);
            registered.add(registry.wrapAsHolder(value));
            if (value instanceof Block block) {
                registered.addAll(block.getStateDefinition().getPossibleStates());
            }
        }
    }
}
