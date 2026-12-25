package dev.moon.hotwire.engine;

import dev.moon.hotwire.redefine.TripwireSites;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.MalformedURLException;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyFlags implements ClassFileTransformer {
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyFlags.class);
    private static @Nullable EarlyFlags running;
    private static @Nullable Instrumentation instrumentation;

    record Own(String mod, Set<String> packages) {
    }

    private final ClassLoader game;

    private final Map<String, Own> modAt;

    EarlyFlags(ClassLoader game, Map<String, Own> modAt) {
        this.game = game;
        this.modAt = Map.copyOf(modAt);
    }

    public static synchronized void begin(Instrumentation jvm, FabricLoader loader, ClassLoader game) {
        if (!TripwireSites.isArmedAtLoad()) {
            return;
        }
        Map<String, Own> modAt = new HashMap<>();
        for (ModContainer mod : loader.getAllMods()) {
            String id = mod.getMetadata().getId();
            if (mod.getContainingMod().isEmpty() && ModPolicy.isSwitchable(id) && mod instanceof ModContainerImpl own) {
                Own packages = new Own(id, readOwnPackages(own));
                for (Path source : own.getCodeSourcePaths()) {
                    try {
                        modAt.put(source.toUri().toURL().toString(), packages);
                    } catch (MalformedURLException e) {
                        LOGGER.debug("[Hotwire] {} is no place a class loads from: {}", source, e.toString());
                    }
                }
            }
        }
        TripwireSites.prepare();
        EarlyFlags flags = new EarlyFlags(game, modAt);
        jvm.addTransformer(flags);
        instrumentation = jvm;
        running = flags;
    }

    public static synchronized void end() {
        if (running != null && instrumentation != null) {
            instrumentation.removeTransformer(running);
            running = null;
        }
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
            @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
        if (name == null || redefining != null || loader != this.game || domain == null) {
            return null;
        }
        CodeSource source = domain.getCodeSource();
        Own own = source == null || source.getLocation() == null ? null
                : this.modAt.get(source.getLocation().toString());
        if (own == null || TripwireSites.isArmed(name) || own.packages().stream().noneMatch(name::startsWith)) {
            return null;
        }
        try {
            return TripwireSites.arm(name, bytes, own.mod());
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            LOGGER.debug("[Hotwire] {} loads without its mod's flag: {}", name, e.toString());
            return null;
        }
    }

    static Set<String> findOwnPackages(Collection<String> entrypoints) {
        Set<String> found = new HashSet<>();
        for (String entrypoint : entrypoints) {
            int end = -1;
            for (int depth = 0; depth < 3; depth++) {
                int dot = entrypoint.indexOf('.', end + 1);
                if (dot < 0) {
                    break;
                }
                end = dot;
            }

            if (entrypoint.lastIndexOf('.', end - 1) > 0) {
                found.add(entrypoint.substring(0, end + 1).replace('.', '/'));
            }
        }
        return found;
    }

    private static Set<String> readOwnPackages(ModContainerImpl mod) {
        List<String> entrypoints = new ArrayList<>();
        LoaderModMetadata metadata = mod.getMetadata();
        for (String key : metadata.getEntrypointKeys()) {
            metadata.getEntrypoints(key).forEach(one -> entrypoints.add(one.getValue()));
        }
        return findOwnPackages(entrypoints);
    }
}
