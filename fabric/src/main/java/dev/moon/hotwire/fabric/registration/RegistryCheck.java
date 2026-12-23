package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.version.Spellings;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RegistryCheck {
    private static final Logger LOGGER = LoggerFactory.getLogger(RegistryCheck.class);
    private final IdentityHashMap<Registry<?>, List<ResourceKey<?>>> keys = new IdentityHashMap<>();
    private boolean told;

    public synchronized void takeKeysOnce() {
        if (this.keys.isEmpty()) {
            for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
                this.keys.put(registry, new ArrayList<>(registry.registryKeySet()));
            }
            return;
        }
        int[] left = {0};
        this.keys.forEach((registry, keys) -> keys.removeIf(key -> {
            boolean gone = isGone(registry, key);
            left[0] += gone ? 1 : 0;
            return gone;
        }));
        if (left[0] > 0) {
            LOGGER.info("[Hotwire] {} registry entries left between two switches", left[0]);
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean isGone(Registry<?> registry, ResourceKey<?> key) {
        return !((Registry<Object>) registry).containsKey((ResourceKey<Object>) key)
                && !ContentRemovals.isEntryOut(key);
    }

    public synchronized void checkAfter(Set<String> switched) {
        if (this.told || this.keys.isEmpty()) {
            return;
        }
        List<String> gone = new ArrayList<>();

        Map<String, Integer> byNamespace = new TreeMap<>();
        int count = 0;
        for (Map.Entry<Registry<?>, List<ResourceKey<?>>> entry : this.keys.entrySet()) {
            for (ResourceKey<?> key : entry.getValue()) {
                if (isGone(entry.getKey(), key)) {
                    count++;
                    byNamespace.merge(Spellings.getKeyId(key).getNamespace(), 1, Integer::sum);
                    if (gone.size() < 8) {
                        gone.add(key.toString());
                    }
                }
            }
        }
        if (count > 0) {
            this.told = true;

            LOGGER.error("[Hotwire] after the switch of {}, {} of the registries' entries are gone, by namespace"
                    + " {}: {}", switched, count, byNamespace.entrySet().stream()
                    .map(one -> one.getKey() + " " + one.getValue()).toList(), gone);
        }
    }
}
