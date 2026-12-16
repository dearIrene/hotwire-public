package dev.moon.hotwire.engine;

import dev.moon.hotwire.jar.ModManifest;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

final class UpdatePartners {
    private UpdatePartners() {
    }

    static Set<String> find(ModManifest incoming, Function<String, @Nullable ModManifest> findInstalled,
            Collection<ModManifest> installed) {
        Set<String> found = new TreeSet<>();
        incoming.getRelation(ModManifest.Relation.BREAKS).forEach((id, ranges) -> {
            ModManifest have = findInstalled.apply(id);
            if (have != null && ModPolicy.satisfies(have.version(), ranges)) {
                found.add(have.id());
            }
        });
        incoming.getRelation(ModManifest.Relation.DEPENDS).forEach((id, ranges) -> {
            ModManifest have = findInstalled.apply(id);
            if (have != null && !ModPolicy.satisfies(have.version(), ranges)) {
                found.add(have.id());
            }
        });
        for (ModManifest other : installed) {
            if (other.id().equals(incoming.id())) {
                continue;
            }
            List<String> breaks = other.getRelation(ModManifest.Relation.BREAKS).get(incoming.id());
            List<String> needs = other.getRelation(ModManifest.Relation.DEPENDS).get(incoming.id());
            if ((breaks != null && ModPolicy.satisfies(incoming.version(), breaks))
                    || (needs != null && !ModPolicy.satisfies(incoming.version(), needs))) {
                found.add(other.id());
            }
        }
        return found;
    }
}
