package dev.moon.hotwire.rebuild;

import dev.moon.hotwire.concurrent.Parallel;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.JarPaths;
import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.ModRoots;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.registration.Owners;
import java.lang.instrument.Instrumentation;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ForeignPatches {
    private static final Logger LOGGER = LoggerFactory.getLogger(ForeignPatches.class);

    private final Instrumentation instrumentation;
    private final TransformerChain chain;
    private final ConstantPools pools;
    private final ClassLoader game;

    private final Map<String, ModJar> jars;
    private final Set<String> family = new HashSet<>();

    private final Set<Path> familyJars = new HashSet<>();

    private final Map<String, Set<String>> rebuiltAtOff = new ConcurrentHashMap<>();
    private final Map<ProtectionDomain, Boolean> familyDomains = new ConcurrentHashMap<>();

    private volatile Class<?>[] scanned = new Class<?>[0];
    private volatile Set<String> copied = Set.of();

    public ForeignPatches(Instrumentation instrumentation, TransformerChain chain, ConstantPools pools,
            ClassLoader game, List<ModJar> jars) {
        this.instrumentation = instrumentation;
        this.chain = chain;
        this.pools = pools;
        this.game = game;
        this.jars = indexById(jars);

        for (ModJar top : jars) {
            Set<String> ids = indexById(List.of(top)).keySet();
            if (!Collections.disjoint(ids, chain.getOwners())) {
                for (String id : ids) {
                    if (ModPolicy.isSwitchable(id)) {
                        this.family.add(id);
                    }
                }
            }
        }
        FabricLoader loader = FabricLoader.getInstance();
        for (ModContainer mod : loader.getAllMods()) {
            if (this.isInFamily(loader, mod)) {
                for (Path root : ModRoots.of(mod)) {
                    Path jar = Owners.findJarOf(root);
                    if (jar != null) {
                        this.familyJars.addAll(JarPaths.findKeysOf(jar));
                    }
                }
                if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                    mod.getOrigin().getPaths().forEach(path -> this.familyJars.addAll(JarPaths.findKeysOf(path)));
                }
            }
        }
    }

    private boolean isInFamily(FabricLoader loader, ModContainer mod) {
        ModContainer at = mod;
        for (int depth = 0; depth < 8; depth++) {
            if (this.family.contains(at.getMetadata().getId())) {
                return true;
            }
            if (at.getOrigin().getKind() != ModOrigin.Kind.NESTED) {
                return false;
            }
            ModContainer parent = loader.getModContainer(at.getOrigin().getParentModId()).orElse(null);
            if (parent == null) {
                return false;
            }
            at = parent;
        }
        return false;
    }

    private boolean fromFamily(Class<?> type) {
        return this.familyDomains.computeIfAbsent(type.getProtectionDomain(), domain -> {
            try {
                CodeSource source = domain.getCodeSource();
                URL location = source == null ? null : source.getLocation();
                return location != null && "file".equals(location.getProtocol())
                        && this.familyJars.contains(Path.of(location.toURI()).toAbsolutePath().normalize());
            } catch (URISyntaxException | RuntimeException e) {
                return false;
            }
        });
    }

    private static Map<String, ModJar> indexById(List<ModJar> jars) {
        Map<String, ModJar> byId = new HashMap<>();
        for (ModJar jar : jars) {
            byId.put(jar.manifest().id(), jar);
            byId.putAll(indexById(jar.nested()));
        }
        return byId;
    }

    public static Function<Class<?>, @Nullable String> makeOwnerFinder(List<ModJar> jars) {
        Map<String, ModJar> byId = indexById(jars);
        return type -> {
            String name = Type.getInternalName(type);
            for (ModJar jar : byId.values()) {
                if (jar.patches().owns().contains(name)) {
                    return jar.manifest().id();
                }
            }
            return null;
        };
    }

    @SuppressWarnings("ReferenceEquality")
    public Set<String> findClassesFor(Set<String> switched, Set<String> on) {
        if (Collections.disjoint(switched, this.family)) {
            return Set.of();
        }
        Set<String> classes = new HashSet<>();
        if (on.containsAll(switched)) {
            switched.forEach(mod -> classes.addAll(this.rebuiltAtOff.getOrDefault(mod, Set.of())));
            Map<String, byte[]> loaded = this.chain.getLoadedWhileOff();
            this.copied = loaded.keySet();
            classes.addAll(this.findChangedOn(loaded, on));
            return classes;
        }
        long start = System.nanoTime();
        Set<String> named = this.findOwnedBy(switched);

        Set<String> off = this.findOwnedOff(on);
        List<Class<?>> read = new ArrayList<>();
        List<Class<?>> others = new ArrayList<>();
        for (Class<?> type : LoadedClassList.of(this.instrumentation)) {
            if (type.getClassLoader() != this.game || type.isHidden()) {
                continue;
            }
            boolean ours = !this.fromFamily(type) && !off.contains(Type.getInternalName(type));
            (ours ? read : others).add(type);
        }

        List<Class<?>> game = new ArrayList<>(read);
        game.addAll(others);
        this.scanned = game.toArray(new Class<?>[0]);
        Predicate<Class<?>> loadedNamed = byClassName(named);
        for (Class<?> type : Parallel.filter(read, type -> this.pools.names(type, named::contains, loadedNamed))) {
            classes.add(Type.getInternalName(type));
        }

        List<String> leftOut = new ArrayList<>();
        for (Class<?> type : Parallel.filter(others, type -> this.pools.names(type, named::contains, loadedNamed))) {
            if (leftOut.size() < 12) {
                leftOut.add(type.getName() + (this.fromFamily(type) ? " (family)" : " (off)"));
            }
        }
        if (!leftOut.isEmpty()) {
            LOGGER.info("[Hotwire] left out as the switched mods' own: {}", leftOut);
        }
        switched.forEach(mod -> this.rebuiltAtOff.put(mod, Set.copyOf(classes)));
        LOGGER.info("[Hotwire] {} of {} classes call {} outside Mixin and are rebuilt with them ({} ms): {}",
                classes.size(), read.size(), switched, (System.nanoTime() - start) / 1_000_000,
                new TreeSet<>(classes));
        return classes;
    }

    @SuppressWarnings("ReferenceEquality")
    public Set<String> findLoadedMeanwhile(Set<String> switched, Set<String> on) {
        if (Collections.disjoint(switched, this.family)) {
            return Set.of();
        }
        if (on.containsAll(switched)) {
            Map<String, byte[]> late = new HashMap<>(this.chain.getLoadedWhileOff());
            late.keySet().removeAll(this.copied);
            this.copied = Set.of();
            return this.findChangedOn(late, on);
        }
        Class<?>[] before = this.scanned;
        this.scanned = new Class<?>[0];
        if (before.length == 0) {
            return Set.of();
        }
        Set<Class<?>> seen = new HashSet<>(Arrays.asList(before));
        Set<String> named = this.findOwnedBy(switched);
        Set<String> off = this.findOwnedOff(on);
        List<Class<?>> fresh = new ArrayList<>();
        for (Class<?> type : LoadedClassList.of(this.instrumentation)) {
            if (type.getClassLoader() == this.game && !type.isHidden() && !seen.contains(type)
                    && !this.fromFamily(type) && !off.contains(Type.getInternalName(type))) {
                fresh.add(type);
            }
        }
        Set<String> classes = new HashSet<>();
        Predicate<Class<?>> loadedNamed = byClassName(named);
        for (Class<?> type : Parallel.filter(fresh, type -> this.pools.names(type, named::contains, loadedNamed))) {
            classes.add(Type.getInternalName(type));
        }

        switched.forEach(mod -> this.rebuiltAtOff.compute(mod, (id, at) -> {
            Set<String> both = new HashSet<>(at == null ? Set.of() : at);
            both.addAll(classes);
            return Set.copyOf(both);
        }));
        return classes;
    }

    private Set<String> findChangedOn(Map<String, byte[]> loaded, Set<String> on) {
        Set<String> changed = new HashSet<>();
        loaded.forEach((name, mixed) -> {
            if (!Arrays.equals(this.chain.apply(name, mixed, on::contains), mixed)) {
                changed.add(name.replace('.', '/'));
            }
        });
        return changed;
    }

    private static Predicate<Class<?>> byClassName(Set<String> internalNames) {
        Set<String> names = new HashSet<>();
        internalNames.forEach(name -> names.add(name.replace('/', '.')));
        return type -> names.contains(type.getName());
    }

    private Set<String> findOwnedBy(Set<String> mods) {
        Set<String> owned = new HashSet<>();
        mods.forEach(mod -> {
            ModJar jar = this.jars.get(mod);
            if (jar != null) {
                owned.addAll(jar.patches().owns());
            }
        });
        return owned;
    }

    private Set<String> findOwnedOff(Set<String> on) {
        Set<String> off = new HashSet<>();
        for (ModJar jar : this.jars.values()) {
            if (!on.contains(jar.manifest().id())) {
                off.addAll(jar.patches().owns());
            }
        }
        return off;
    }
}
