package dev.moon.hotwire.switching;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.redefine.BatchRider;
import dev.moon.hotwire.redefine.ClassRebuilder;
import dev.moon.hotwire.redefine.DuckBridge;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.RebuildException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class DuckRebridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(DuckRebridge.class);

    private DuckRebridge() {
    }

    static Set<String> findCalledAcross(Set<String> movedNow, Set<String> movedBefore) {
        Set<String> fresh = new HashSet<>(movedNow);
        fresh.removeAll(movedBefore);
        fresh.removeIf(method -> method.startsWith("<") || method.substring(0, method.indexOf('(')).contains("$"));
        return fresh;
    }

    static void runAfterSwitch(Set<String> bridged, Set<String> movedBefore, Map<String, ModMixins> mods,
            SwitchApplier.Game game, ClassRebuilder rebuilder) {
        Set<String> fresh = new HashSet<>(Linker.getEverDucks());
        fresh.removeAll(bridged);
        Set<String> moved = findCalledAcross(Linker.getMoved(), movedBefore);
        if (fresh.isEmpty() && moved.isEmpty()) {
            return;
        }
        try {
            run(fresh, moved, mods, game, rebuilder);
            bridged.addAll(fresh);
        } catch (RebuildException | RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] Loaded classes could not be bridged to the new ducks {} and moved methods {}",
                    fresh, moved, e);
        }
    }

    static void run(Set<String> fresh, Set<String> moved, Map<String, ModMixins> mods, SwitchApplier.Game game,
            ClassRebuilder rebuilder) throws RebuildException {
        Map<Class<?>, byte[]> bridged = Objects.requireNonNull(bridge(fresh, moved, mods, game, rebuilder, Set.of()));
        if (!bridged.isEmpty()) {
            logBridged(bridged, fresh, moved);
            redefineEachIfRefused(rebuilder, bridged);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static @Nullable Map<Class<?>, byte[]> bridge(Set<String> fresh, Set<String> moved,
            Map<String, ModMixins> mods, SwitchApplier.Game game, ClassRebuilder rebuilder, Set<Class<?>> leftOut) {
        Map<Class<?>, byte @Nullable []> found = new LinkedHashMap<>();
        int[] read = new int[1];
        Map<String, Set<String>> owners = moved.isEmpty() ? Map.of()
                : findOwners(moved, rebuilder.getLoadedClasses());
        mods.values().forEach(mixins -> {
            boolean declares = fresh.stream().anyMatch(mixins.owns()::contains);

            boolean calls = moved.stream().anyMatch(method -> mixins.calledNames().canCall(method)
                    && (!owners.containsKey(method) || owners.get(method).stream()
                            .anyMatch(owner -> mixins.calledNames().canCall(owner, method))));
            if (!declares && !calls) {
                return;
            }
            for (String name : mixins.owns()) {
                Class<?> loaded = game.findLoaded(name);

                byte[] jar = loaded == null ? null : game.findClassFile(name);
                read[0] += jar == null ? 0 : 1;
                if (loaded != null && (jar == null || DuckBridge.names(jar, declares ? fresh : Set.of(),
                        calls ? moved : Set.of()))) {
                    found.put(loaded, jar);
                }
            }
        });
        List<Class<?>> candidates = new ArrayList<>(found.keySet());
        if (candidates.stream().anyMatch(leftOut::contains)) {
            return null;
        }
        LOGGER.info("[Hotwire] the new ducks {} and moved {} were looked for in {} loaded classes read from their jars;"
                + " {} name them", fresh.size(), moved, read[0], candidates.size());
        Map<Class<?>, byte[]> bridged = new LinkedHashMap<>();
        if (candidates.isEmpty()) {
            return bridged;
        }
        Set<String> ducks = Linker.getEverDucks();
        List<String> unread = new ArrayList<>();
        Map<String, byte[]> together;
        try {
            together = rebuilder.getLoadedBytes().readCurrent(candidates);
        } catch (RebuildException | RuntimeException | LinkageError e) {
            together = Map.of();
        }
        for (Class<?> type : candidates) {
            byte[] bytes = together.get(Type.getInternalName(type));
            try {
                if (bytes == null) {
                    bytes = rebuilder.getLoadedBytes().readCurrent(List.of(type)).get(Type.getInternalName(type));
                }
            } catch (RebuildException | RuntimeException | LinkageError e) {
                unread.add(type.getName() + " (" + e + ")");
                continue;
            }
            byte[] rewritten = bytes == null ? null : DuckBridge.bridgeInstructions(bytes, ducks);
            if (rewritten != null && rewritten != bytes) {
                noteDropped(type, rewritten, found.get(type));
                bridged.put(type, rewritten);
            }
        }
        if (!unread.isEmpty()) {
            LOGGER.warn("[Hotwire] {} loaded classes could not be read to bridge them to the new ducks {}: {}",
                    unread.size(), fresh, unread.stream().limit(8).toList());
        }
        return bridged;
    }

    private static void logBridged(Map<Class<?>, byte[]> bridged, Set<String> fresh, Set<String> moved) {
        LOGGER.info("[Hotwire] {} loaded classes cast to the new ducks {} or call the moved {} and are bridged: {}",
                bridged.size(), fresh, moved, bridged.keySet().stream().map(Class::getName).limit(8).toList());
    }

    private static void noteDropped(Class<?> type, byte[] current, byte @Nullable [] jar) {
        Set<String> dropped = jar == null ? Set.of() : DuckBridge.findDroppedFields(current, jar);
        if (!dropped.isEmpty()) {
            LOGGER.info("[Hotwire] {} as the JVM has it lacks fields its jar declares: {}", type.getName(),
                    dropped.stream().map(field -> type.getName() + "#" + field).toList());
        }
    }

    static final class Ride implements BatchRider {
        private final Set<String> bridged;
        private final Map<String, ModMixins> mods;
        private final SwitchApplier.Game game;
        private final ClassRebuilder rebuilder;

        private @Nullable Set<String> movedDone;

        private Set<String> ridingDucks = Set.of();
        private Set<String> ridingMoved = Set.of();

        Ride(Set<String> bridged, Map<String, ModMixins> mods, SwitchApplier.Game game, ClassRebuilder rebuilder) {
            this.bridged = bridged;
            this.mods = mods;
            this.game = game;
            this.rebuilder = rebuilder;
        }

        synchronized void arm(Set<String> movedBefore) {
            this.movedDone = new HashSet<>(movedBefore);
        }

        synchronized Set<String> disarm() {
            Set<String> done = this.movedDone == null ? Set.of() : Set.copyOf(this.movedDone);
            this.movedDone = null;
            return done;
        }

        @Override
        public synchronized Map<Class<?>, byte[]> take(Set<Class<?>> rebuilt) {
            Set<String> done = this.movedDone;
            if (done == null) {
                return Map.of();
            }
            Set<String> fresh = new HashSet<>(Linker.getEverDucks());
            fresh.removeAll(this.bridged);
            Set<String> moved = findCalledAcross(Linker.getMoved(), done);
            if (fresh.isEmpty() && moved.isEmpty()) {
                return Map.of();
            }
            Map<Class<?>, byte[]> made;
            try {
                made = bridge(fresh, moved, this.mods, this.game, this.rebuilder, rebuilt);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.info("[Hotwire] the bridge to the new ducks {} goes after the switch: {}", fresh, e.toString());
                return Map.of();
            }
            if (made == null) {
                return Map.of();
            }
            if (made.isEmpty()) {
                this.bridged.addAll(fresh);
                done.addAll(moved);
                return Map.of();
            }
            logBridged(made, fresh, moved);
            this.ridingDucks = fresh;
            this.ridingMoved = moved;
            return made;
        }

        @Override
        public synchronized void finish(Map<Class<?>, byte[]> riding, boolean took, boolean left) {
            Set<String> done = this.movedDone;
            try {
                if (!took && !left) {
                    return;
                }
                if (!took) {
                    redefineEachIfRefused(this.rebuilder, riding);
                }
                this.bridged.addAll(this.ridingDucks);
                if (done != null) {
                    done.addAll(this.ridingMoved);
                }
            } catch (RuntimeException | LinkageError e) {
                LOGGER.error("[Hotwire] Loaded classes could not be bridged to the new ducks {} and moved methods {}",
                        this.ridingDucks, this.ridingMoved, e);
            } finally {
                this.ridingDucks = Set.of();
                this.ridingMoved = Set.of();
            }
        }
    }

    private static Map<String, Set<String>> findOwners(Set<String> moved, Class<?>[] loaded) {
        Map<Class<?>, Set<String>> namesOf = new HashMap<>();
        Map<Class<?>, List<String>> methodsOf = new HashMap<>();
        Linker.getMovedByTarget().forEach((target, methods) -> {
            List<String> here = methods.stream().filter(moved::contains).toList();
            if (!here.isEmpty()) {
                methodsOf.put(target, here);
                Set<String> names = new HashSet<>();
                addSupertypes(target, names);
                namesOf.put(target, names);
            }
        });
        if (methodsOf.isEmpty()) {
            return Map.of();
        }
        List<Class<?>> interfaces = methodsOf.keySet().stream().filter(Class::isInterface).toList();
        for (Class<?> type : loaded) {
            if (type.isArray()) {
                continue;
            }
            for (Class<?> up = type.getSuperclass(); up != null; up = up.getSuperclass()) {
                Set<String> names = namesOf.get(up);
                if (names != null) {
                    names.add(Type.getInternalName(type));
                }
            }
            for (Class<?> target : interfaces) {
                if (type != target && target.isAssignableFrom(type)) {
                    Objects.requireNonNull(namesOf.get(target)).add(Type.getInternalName(type));
                }
            }
        }
        Map<String, Set<String>> owners = new HashMap<>();
        methodsOf.forEach((target, methods) -> methods.forEach(method -> owners.computeIfAbsent(method,
                key -> new HashSet<>()).addAll(Objects.requireNonNull(namesOf.get(target)))));
        return owners;
    }

    private static void addSupertypes(Class<?> type, Set<String> into) {
        if (into.add(Type.getInternalName(type))) {
            for (Class<?> up : type.getInterfaces()) {
                addSupertypes(up, into);
            }
            if (type.getSuperclass() != null) {
                addSupertypes(type.getSuperclass(), into);
            }
        }
    }

    private static void redefineEachIfRefused(ClassRebuilder rebuilder, Map<Class<?>, byte[]> bridged) {
        List<String> refused = new ArrayList<>();
        List<String> unlinkable = new ArrayList<>();
        redefineHalves(rebuilder, List.copyOf(bridged.entrySet()), refused, unlinkable, true);
        if (!unlinkable.isEmpty()) {
            LOGGER.info("[Hotwire] {} loaded classes keep their old calls: they cannot be linked, a class they need"
                    + " being missing, so their code never runs: {}", unlinkable.size(),
                    unlinkable.stream().limit(8).toList());
        }
        if (!refused.isEmpty()) {
            LOGGER.error("[Hotwire] {} loaded classes could not be bridged and keep their old calls: {}",
                    refused.size(), refused.stream().limit(8).toList());
        }
    }

    private static void redefineHalves(ClassRebuilder rebuilder, List<Map.Entry<Class<?>, byte[]>> part,
            List<String> refused, List<String> unlinkable, boolean whole) {
        Map<Class<?>, byte[]> classes = new LinkedHashMap<>();
        part.forEach(entry -> classes.put(entry.getKey(), entry.getValue()));
        try {
            rebuilder.redefine(classes);
            return;
        } catch (RebuildException e) {
            if (whole) {
                LOGGER.info("[Hotwire] the JVM refused the bridged classes as a batch; its halves go alone: {}",
                        e.getMessage());
            }
            if (part.size() == 1) {
                Map.Entry<Class<?>, byte[]> one = part.getFirst();
                (isUnlinkable(e) ? unlinkable : refused).add(one.getKey().getName() + " (" + e.getCause() + ")");
                dumpRefused(one.getKey().getName(), one.getValue());
                return;
            }
        }
        int half = part.size() / 2;
        redefineHalves(rebuilder, part.subList(0, half), refused, unlinkable, false);
        redefineHalves(rebuilder, part.subList(half, part.size()), refused, unlinkable, false);
    }

    static boolean isUnlinkable(Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof InternalError && String.valueOf(at.getMessage()).endsWith("failed: invalid class")) {
                return true;
            }
        }
        return false;
    }

    private static void dumpRefused(String name, byte[] bytes) {
        String folder = Flags.DUMP;
        if (folder == null) {
            return;
        }
        try {
            Path base = Path.of(folder).resolve("refused-bridge");
            Files.createDirectories(base);
            Files.write(base.resolve(name + ".class"), bytes);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the refused class {} could not be written out", name, e);
        }
    }
}
