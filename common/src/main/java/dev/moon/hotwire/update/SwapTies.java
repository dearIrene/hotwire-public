package dev.moon.hotwire.update;

import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jar.ModManifest.Relation;
import dev.moon.hotwire.jar.VersionRanges;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

final class SwapTies {
    private record Jar(List<ModManifest> mods, Map<String, List<String>> versions) {
        List<String> versionsOf(String id) {
            return this.versions.getOrDefault(id, List.of());
        }
    }

    private record Sides(Jar now, Jar next) {
    }

    private static final Jar NONE = new Jar(List.of(), Map.of());

    private final Map<String, Sides> sides = new HashMap<>();

    private final List<Path> rest;
    private @Nullable List<Jar> readRest;
    private final Path mods;

    private @Nullable List<ModManifest> readUsers;

    SwapTies(List<Path> rest, Path mods) {
        this.rest = rest;
        this.mods = mods;
    }

    void add(UpdateQueue.Entry entry, @Nullable Path now, @Nullable Path next) {
        this.sides.put(entry.modId(), next == null ? new Sides(NONE, NONE)
                : new Sides(now == null ? NONE : read(now, entry.modId(), entry.fromVersion()),
                        read(next, entry.modId(), entry.toVersion())));
    }

    void addBack(UpdateQueue.AppliedJar one, Path put, @Nullable Path old) {
        this.sides.put(one.modId(), new Sides(read(put, one.modId(), one.toVersion()),
                old == null ? NONE : read(old, one.modId(), one.fromVersion())));
    }

    private static Jar read(Path jar, String id, String version) {
        List<ModManifest> mods = JarLookup.findManifests(jar);
        if (mods.isEmpty()) {
            return new Jar(mods, Map.of(id, List.of(version)));
        }
        Map<String, List<String>> versions = new HashMap<>();
        for (ModManifest mod : mods) {
            versions.computeIfAbsent(mod.id(), any -> new ArrayList<>()).add(mod.version());
            mod.provides().forEach(other -> versions.computeIfAbsent(other, any -> new ArrayList<>())
                    .add(mod.version()));
        }
        return new Jar(mods, versions);
    }

    void forget(String modId) {
        this.sides.remove(modId);
    }

    boolean startsBeside(String going, String staying) {
        Sides goes = this.sides.get(going);
        Sides stays = this.sides.get(staying);
        return goes == null || stays == null || (isMet(goes.next(), stays.now(), stays.next())
                && isMet(stays.now(), goes.next(), goes.now()) && !this.isLostBetween(goes, stays));
    }

    private boolean isLostBetween(Sides goes, Sides stays) {
        Set<String> moved = new HashSet<>(goes.now().versions().keySet());
        moved.retainAll(stays.next().versions().keySet());
        moved.removeIf(id -> goes.next().versionsOf(id).containsAll(goes.now().versionsOf(id)));
        if (moved.isEmpty()) {
            return false;
        }
        List<ModManifest> users = this.readUsers;
        if (users == null) {
            users = StartChanges.listJars(this.mods).stream().map(JarLookup::findManifest).filter(Objects::nonNull)
                    .toList();
            this.readUsers = users;
        }
        return users.stream().filter(user -> !this.sides.containsKey(user.id()))
                .flatMap(user -> user.getRelation(Relation.DEPENDS).entrySet().stream())
                .anyMatch(needs -> moved.contains(needs.getKey()) && this.isLost(needs.getKey(), needs.getValue(),
                        goes, stays));
    }

    private boolean isLost(String id, List<String> ranges, Sides goes, Sides stays) {
        return isAny(goes.now().versionsOf(id), ranges, true) && isAny(stays.next().versionsOf(id), ranges, true)
                && !isAny(goes.next().versionsOf(id), ranges, true) && !isAny(stays.now().versionsOf(id), ranges, true)
                && !this.isMetByRest(id, ranges);
    }

    private boolean isMet(Jar jar, Jar beside, Jar instead) {
        for (ModManifest mod : jar.mods()) {
            for (Map.Entry<String, List<String>> needs : mod.getRelation(Relation.DEPENDS).entrySet()) {
                String id = needs.getKey();
                boolean asked = !beside.versionsOf(id).isEmpty() || !instead.versionsOf(id).isEmpty();
                if (asked && !isAny(beside.versionsOf(id), needs.getValue(), true)
                        && !isAny(jar.versionsOf(id), needs.getValue(), true)
                        && !this.isMetByRest(id, needs.getValue())) {
                    return false;
                }
            }
            for (Map.Entry<String, List<String>> breaks : mod.getRelation(Relation.BREAKS).entrySet()) {
                if (isAny(beside.versionsOf(breaks.getKey()), breaks.getValue(), false)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isMetByRest(String id, List<String> ranges) {
        List<Jar> jars = this.readRest;
        if (jars == null) {
            jars = this.rest.stream().map(jar -> read(jar, "", "")).toList();
            this.readRest = jars;
        }
        return jars.stream().anyMatch(jar -> isAny(jar.versionsOf(id), ranges, true));
    }

    private static boolean isAny(List<String> versions, List<String> ranges, boolean need) {
        try {
            return versions.stream().anyMatch(version -> need ? VersionRanges.satisfies(version, ranges)
                    : VersionRanges.isNamedBy(version, ranges));
        } catch (LinkageError e) {
            return !need;
        }
    }
}
