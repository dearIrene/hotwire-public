package dev.moon.hotwire.fabric;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.moon.hotwire.engine.ModPolicy;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class EarlyMixinOwners {
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyMixinOwners.class);

    private EarlyMixinOwners() {
    }

    static Set<String> findFixedMods() {
        Set<String> fixed = new HashSet<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            String id = mod.getMetadata().getId();
            if (!ModPolicy.isSwitchable(id)) {
                fixed.add(id);
            }
        }
        fixed.add("hotwire");
        return fixed;
    }

    static Function<String, @Nullable String> readOwners(Set<String> fixed) {
        AtomicReference<@Nullable List<String[]>> read = new AtomicReference<>();

        ThreadLocal<Boolean> reading = ThreadLocal.withInitial(() -> false);
        return mixin -> {
            List<String[]> packages = read.get();
            if (packages == null) {
                if (reading.get()) {
                    return null;
                }
                List<String[]> found = new ArrayList<>();
                reading.set(true);
                try {
                    readPackages(fixed, found);
                } finally {
                    reading.remove();
                }
                packages = List.copyOf(found);
                read.compareAndSet(null, packages);
            }

            String[] best = null;
            for (String[] each : packages) {
                if (mixin.startsWith(each[0]) && (best == null || each[0].length() > best[0].length())) {
                    best = each;
                }
            }
            return best == null ? null : best[1];
        };
    }

    private static void readPackages(Set<String> fixed, List<String[]> into) {
        FabricLoader loader = FabricLoader.getInstance();
        for (ModContainer mod : loader.getAllMods()) {
            String id = mod.getMetadata().getId();
            if (!fixed.contains(id) || !(mod.getMetadata() instanceof LoaderModMetadata metadata)) {
                continue;
            }
            for (String config : metadata.getMixinConfigs(loader.getEnvironmentType())) {
                Path file = mod.findPath(config).orElse(null);
                if (file == null) {
                    continue;
                }

                try (Reader reader = Files.newBufferedReader(file)) {
                    JsonElement root = JsonParser.parseReader(reader);
                    JsonElement named = root.isJsonObject() ? root.getAsJsonObject().get("package") : null;
                    if (named != null && named.isJsonPrimitive()) {
                        into.add(new String[] {named.getAsString() + ".", id});
                    }
                } catch (IOException | JsonParseException e) {
                    LOGGER.debug("[Hotwire] {}'s {} was not read: {}", id, config, e.toString());
                }
            }
        }
    }
}
