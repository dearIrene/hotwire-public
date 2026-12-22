package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.jar.AccessWidenerText;
import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.WidenerUses;
import dev.moon.hotwire.redefine.AccessBridge;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.Relocations;
import dev.moon.hotwire.redefine.ShutOverrides;
import dev.moon.hotwire.ui.Lang;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class AddWideners {
    private static final Logger LOGGER = LoggerFactory.getLogger(AddWideners.class);
    private final ModAdder.Engine engine;

    private final Set<Class<?>> accessible = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    private final Map<Path, JarUseReader.JarClasses> reads = new ConcurrentHashMap<>();

    AddWideners(ModAdder.Engine engine) {
        this.engine = engine;
    }

    private JarUseReader.@Nullable JarClasses readJar(@Nullable Path path) {
        if (path == null) {
            return null;
        }
        JarUseReader.JarClasses known = this.reads.get(path);
        if (known != null) {
            return known;
        }
        JarUseReader.JarClasses read = JarUseReader.readJar(path);
        if (read != null) {
            this.reads.put(path, read);
        }
        return read;
    }

    void forget(Path path) {
        this.reads.remove(path);
    }

    void forgetAll() {
        this.reads.clear();
    }

    private void openAccessor(Class<?> type) {
        if (this.accessible.add(type)) {
            AccessBridge.open(type);
        }
    }

    private void openAccessors(WidenerUses.Openings openings) {
        for (String opened : openings.classes()) {
            Class<?> type = this.engine.findLoaded(opened);
            if (type == null) {
                try {
                    type = Class.forName(opened.replace('/', '.'), false, AddWideners.class.getClassLoader());
                } catch (ClassNotFoundException | LinkageError e) {
                    LOGGER.info("[Hotwire] {} has no accessor: {}", opened, e.toString());
                    continue;
                }
            }
            this.openAccessor(type);
        }
    }

    Optional<String> findWidenerRefusal(ModJar part, @Nullable Path path, Collection<ModJar> all) {
        Optional<String> own = this.findOwnRefusal(part, path);
        if (own.isPresent()) {
            return own;
        }
        return this.findUsesBeside(part, path, all).stream().filter(use -> !use.isFixable()
                && !JarUseReader.isMovable(use, this.readJar(path), this.engine, false)).findFirst()
                .map(use -> Lang.get("hotwire.add.widener_loaded", part.manifest().name(), use.describe()));
    }

    private List<WidenerUses.Use> findUsesBeside(ModJar part, @Nullable Path path, Collection<ModJar> all) {
        Set<String> own = part.accessWidener().stream().flatMap(widener -> widener.getClauses().stream())
                .map(AddWideners::nameClause).collect(Collectors.toSet());
        Map<String, AccessWidenerText.Clause> beside = new LinkedHashMap<>();
        for (ModJar other : all) {
            other.accessWidener().ifPresent(widener -> widener.getClausesOnLoadedClasses(this.engine::isLoaded)
                    .forEach(clause -> beside.putIfAbsent(nameClause(clause), clause)));
        }
        beside.keySet().removeAll(own);

        JarUseReader.JarClasses jar = beside.isEmpty() ? null : this.readJar(path);
        if (jar == null) {
            return List.of();
        }
        Set<String> owners = beside.values().stream().map(clause -> clause.owner().replace('.', '/'))
                .collect(Collectors.toSet());
        Map<String, byte[]> under = new LinkedHashMap<>();
        jar.classes().forEach((name, bytes) -> {
            if (ClassHeader.of(bytes).findAbove().stream().anyMatch(owners::contains)) {
                under.put(name, bytes);
            }
        });
        return under.isEmpty() ? List.of() : JarUseReader.findUsesOf(new JarUseReader.JarClasses(under, jar.texts()),
                List.copyOf(beside.values()), this.engine);
    }

    private static String nameClause(AccessWidenerText.Clause clause) {
        return clause.kind() + " " + clause.owner() + " " + clause.text();
    }

    private Optional<String> findOwnRefusal(ModJar part, @Nullable Path path) {
        Optional<String> agent = AddSupport.findAgentRefusal(part.manifest().name(), this.readJar(path));
        if (agent.isPresent()) {
            return agent;
        }
        if (part.accessWidener().isEmpty()) {
            return Optional.empty();
        }
        AccessWidenerText widener = part.accessWidener().get();
        String name = part.manifest().name();
        try {
            LoaderClassTweaker.check(widener, name);
        } catch (IllegalArgumentException e) {
            return Optional.of(Objects.requireNonNull(e.getMessage()));
        }
        List<AccessWidenerText.Clause> loaded = widener.getClausesOnLoadedClasses(this.engine::isLoaded);
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        List<AccessWidenerText.Clause> unbridgeable = WidenerUses.findUnbridgeable(loaded, this.engine)
                .stream().filter(clause -> path == null || !WidenerUses.JUDGED_BY_USE.contains(clause.kind())).toList();
        if (!unbridgeable.isEmpty()) {
            return Optional.of(AccessWidenerText.describeRefusal(name, unbridgeable.get(0)));
        }
        JarUseReader.JarClasses jar = this.readJar(path);
        for (WidenerUses.Use use : JarUseReader.findUsesOf(jar, loaded, this.engine)) {
            if (!use.isFixable() && !JarUseReader.isMovable(use, jar, this.engine, false)) {
                return Optional.of(Lang.get("hotwire.add.widener_loaded", name, use.describe()));
            }
        }
        return Optional.empty();
    }

    Optional<String> findRefusalOfUpdate(AccessWidenerText widener, String name, Path path,
            Predicate<String> bridged) {
        try {
            LoaderClassTweaker.check(widener, name);
        } catch (IllegalArgumentException e) {
            return Optional.of(Objects.requireNonNull(e.getMessage()));
        }
        List<AccessWidenerText.Clause> loaded = widener.getClausesOnLoadedClasses(bridged);
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        List<AccessWidenerText.Clause> unbridgeable = WidenerUses.findUnbridgeable(loaded, this.engine)
                .stream().filter(clause -> !WidenerUses.JUDGED_BY_USE.contains(clause.kind())).toList();
        if (!unbridgeable.isEmpty()) {
            return Optional.of(AccessWidenerText.describeRefusal(name, unbridgeable.get(0)));
        }
        JarUseReader.JarClasses jar = this.readJar(path);
        for (WidenerUses.Use use : JarUseReader.findUsesOf(jar, loaded, this.engine)) {
            if (!use.isFixableInUpdate()) {
                return Optional.of(Lang.get("hotwire.update.widener_loaded", name, use.describe()));
            }
        }
        return Optional.empty();
    }

    void openOfUpdate(AccessWidenerText widener, ModJar part, Predicate<String> bridged) {
        LoaderClassTweaker.apply(widener, part.manifest().name(), bridged);
        List<AccessWidenerText.Clause> loaded = widener.getClausesOnLoadedClasses(bridged);
        WidenerUses.Openings openings = WidenerUses.findOpenings(loaded, this.engine);
        if (!openings.isEmpty()) {
            Linker.open(openings);
            this.openAccessors(openings);
            LOGGER.info("[Hotwire] {}'s update opens {} classes and {} members through the bridge",
                    part.manifest().id(), openings.classes().size(), openings.members().size());
        }
    }

    void openLoaded(ModJar part, @Nullable Path path, Collection<ModJar> all) {
        List<AccessWidenerText.Clause> loaded = part.accessWidener()
                .map(widener -> widener.getClausesOnLoadedClasses(this.engine::isLoaded)).orElse(List.of());
        List<WidenerUses.Use> uses = this.findUsesBeside(part, path, all);
        if (!loaded.isEmpty() || !uses.isEmpty()) {
            JarUseReader.JarClasses jar = this.readJar(path);
            uses = new ArrayList<>(uses);
            uses.addAll(JarUseReader.findUsesOf(jar, loaded, this.engine));

            Map<String, String> moves = new LinkedHashMap<>();
            Map<String, String> adopted = new LinkedHashMap<>();
            Relocations relocations = this.engine.getApplier().getRebuilder().getRelocations();
            for (WidenerUses.Use use : uses) {
                if (jar != null && !moves.containsKey(use.inClass())
                        && JarUseReader.isMovable(use, jar, this.engine, true)) {
                    String target = Relocations.findTarget(use.inClass(), use.owner());
                    moves.put(use.inClass(), target);
                    relocations.register(use.inClass(), target, jar.classes());
                    LOGGER.info("[Hotwire] {} moves to {}, beside {}", use.inClass(), target, use.owner());
                }
                if (use.kind() == WidenerUses.Kind.OVERRIDE) {
                    ShutOverrides.register(part.manifest().id(), use.owner(), use.name() + use.desc(), use.inClass());
                }
                if (use.kind() == WidenerUses.Kind.PARENT_CONSTRUCTOR) {
                    adopted.put(use.inClass(), use.owner());
                }
            }

            adopted.forEach((inClass, owner) -> {
                String loadsAs = moves.getOrDefault(inClass, inClass);
                this.engine.getApplier().adopt(loadsAs);
                LOGGER.info("[Hotwire] {} is made by adoption: {}'s constructor stays closed", loadsAs, owner);
            });
            if (!moves.isEmpty()) {
                Map<String, byte[]> generated = new LinkedHashMap<>();
                moves.forEach((moved, target) -> generated.put(target, relocations.remap(
                        Objects.requireNonNull(Objects.requireNonNull(jar).classes().get(moved)))));
                this.engine.getApplier().getRebuilder().getHooks().onGenerated(generated);
            }
            WidenerUses.Openings openings = WidenerUses.findOpenings(loaded, this.engine);
            if (!openings.isEmpty()) {
                Linker.open(openings);
                this.openAccessors(openings);
                LOGGER.info("[Hotwire] {} opens {} loaded classes and {} members for its own code through the bridge",
                        part.manifest().id(), openings.classes().size(), openings.members().size());
            }
        }
    }
}
