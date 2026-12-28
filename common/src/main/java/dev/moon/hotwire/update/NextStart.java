package dev.moon.hotwire.update;

import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.ModManifest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class NextStart {
    public interface Game {
        @Nullable String findVersionOf(String id);

        boolean satisfies(String version, List<String> ranges);

        String resolve(String id);

        Collection<ModManifest> getInstalled();
    }

    public record Unmet(String entry, ModManifest mod, String other, List<String> ranges, @Nullable String has,
            boolean breaks, boolean asking) {
    }

    private NextStart() {
    }

    public static @Nullable Unmet findUnmet(Map<String, Map<String, ModManifest>> waiting, Game game) {
        for (Map.Entry<String, Map<String, ModManifest>> entry : waiting.entrySet()) {
            for (ModManifest mod : entry.getValue().values()) {
                Unmet own = findOwn(entry.getKey(), mod, waiting, game);

                if (own != null && !mod.id().equals(entry.getKey()) && !isAsked(mod, waiting, game)) {
                    continue;
                }
                Unmet unmet = own != null ? own : findAsked(entry.getKey(), mod, entry.getValue(), waiting, game);
                if (unmet != null) {
                    return unmet;
                }
            }
        }
        return null;
    }

    public static Map<String, String> findStillNeeded(Collection<ModJar> jars, Set<String> leaving,
            BiPredicate<String, List<String>> satisfies) {
        Map<String, String> needed = new TreeMap<>();
        List<ModJar> going = new ArrayList<>();
        List<ModManifest> there = new ArrayList<>();
        Deque<ModManifest> asking = new ArrayDeque<>();
        for (ModJar jar : jars) {
            if (leaving.contains(jar.manifest().id())) {
                going.add(jar);
            } else {
                listMods(jar).forEach(there::add);
                asking.add(jar.manifest());
            }
        }

        Set<ModManifest> asked = new HashSet<>(asking);
        while (!asking.isEmpty()) {
            ModManifest mod = asking.remove();
            List<Predicate<ModManifest>> needs = new ArrayList<>();
            mod.getRelation(ModManifest.Relation.DEPENDS).forEach((id, ranges) ->
                    needs.add(one -> meets(one, id, ranges, satisfies)));
            mod.entrypoints().values().stream().flatMap(List::stream).map(ModManifest.Entrypoint::adapter).distinct()
                    .forEach(language -> needs.add(one -> one.languageAdapters().containsKey(language)));
            for (Predicate<ModManifest> need : needs) {
                if (there.stream().noneMatch(need)) {
                    going.stream().filter(jar -> listMods(jar).anyMatch(need))
                            .min(Comparator.comparing(jar -> !need.test(jar.manifest())))
                            .ifPresent(jar -> {
                                needed.put(jar.manifest().id(), mod.id());
                                going.remove(jar);
                                listMods(jar).forEach(there::add);
                                if (asked.add(jar.manifest())) {
                                    asking.add(jar.manifest());
                                }
                            });
                }
                there.stream().filter(need).filter(asked::add).forEach(asking::add);
            }
        }
        return needed;
    }

    private static boolean meets(ModManifest mod, String id, List<String> ranges,
            BiPredicate<String, List<String>> satisfies) {
        return (mod.id().equals(id) || mod.provides().contains(id)) && satisfies.test(mod.version(), ranges);
    }

    private static Stream<ModManifest> listMods(ModJar jar) {
        return Stream.concat(Stream.of(jar.manifest()), jar.nested().stream().flatMap(NextStart::listMods));
    }

    private static @Nullable Unmet findOwn(String entry, ModManifest mod, Map<String, Map<String, ModManifest>> waiting,
            Game game) {
        for (Map.Entry<String, List<String>> wants : mod.getRelation(ModManifest.Relation.DEPENDS).entrySet()) {
            String has = findVersion(wants.getKey(), waiting, game);

            if (has == null || (!wants.getValue().isEmpty() && !game.satisfies(has, wants.getValue()))) {
                return new Unmet(entry, mod, wants.getKey(), wants.getValue(), has, false, false);
            }
        }
        for (Map.Entry<String, List<String>> breaks : mod.getRelation(ModManifest.Relation.BREAKS).entrySet()) {
            String has = findVersion(breaks.getKey(), waiting, game);
            if (has != null && game.satisfies(has, breaks.getValue())) {
                return new Unmet(entry, mod, breaks.getKey(), breaks.getValue(), has, true, false);
            }
        }
        return null;
    }

    private static @Nullable Unmet findAsked(String entry, ModManifest mod, Map<String, ModManifest> beside,
            Map<String, Map<String, ModManifest>> waiting, Game game) {
        for (ModManifest installed : game.getInstalled()) {
            ModManifest other = findComing(installed.id(), waiting);
            other = other != null ? other : installed;
            if (beside.containsKey(other.id())) {
                continue;
            }
            for (Map.Entry<String, List<String>> wants : other.getRelation(ModManifest.Relation.DEPENDS).entrySet()) {
                if (isNamed(wants.getKey(), mod, game) && !wants.getValue().isEmpty()
                        && !game.satisfies(mod.version(), wants.getValue())) {
                    return new Unmet(entry, mod, other.id(), wants.getValue(), other.version(), false, true);
                }
            }
            for (Map.Entry<String, List<String>> breaks : other.getRelation(ModManifest.Relation.BREAKS).entrySet()) {
                if (isNamed(breaks.getKey(), mod, game) && game.satisfies(mod.version(), breaks.getValue())) {
                    return new Unmet(entry, mod, other.id(), breaks.getValue(), other.version(), true, true);
                }
            }
        }
        return null;
    }

    private static boolean isAsked(ModManifest mod, Map<String, Map<String, ModManifest>> waiting, Game game) {
        List<ModManifest> others = new ArrayList<>(game.getInstalled());
        waiting.values().forEach(brought -> others.addAll(brought.values()));
        for (ModManifest other : others) {
            if (other.id().equals(mod.id())) {
                continue;
            }
            for (String id : other.getRelation(ModManifest.Relation.DEPENDS).keySet()) {
                if (isNamed(id, mod, game)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isNamed(String id, ModManifest mod, Game game) {
        return id.equals(mod.id()) || mod.provides().contains(id) || game.resolve(id).equals(mod.id());
    }

    private static @Nullable String findVersion(String id, Map<String, Map<String, ModManifest>> waiting, Game game) {
        ModManifest coming = findComing(id, waiting);
        coming = coming != null ? coming : findComing(game.resolve(id), waiting);
        return coming != null ? coming.version() : game.findVersionOf(id);
    }

    private static @Nullable ModManifest findComing(String id, Map<String, Map<String, ModManifest>> waiting) {
        for (Map<String, ModManifest> brought : waiting.values()) {
            ModManifest named = brought.get(id);
            if (named != null) {
                return named;
            }
            for (ModManifest mod : brought.values()) {
                if (mod.provides().contains(id)) {
                    return mod;
                }
            }
        }
        return null;
    }
}
