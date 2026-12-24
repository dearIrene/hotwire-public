package dev.moon.hotwire.jar;

import java.util.List;
import java.util.Optional;

public record ModJar(String name, ModManifest manifest, ModPatches patches, List<ModJar> nested,
        List<String> nestedNotMods,
        Optional<AccessWidenerText> accessWidener) {
    public ModJar {
        nested = List.copyOf(nested);
        nestedNotMods = List.copyOf(nestedNotMods);
    }

    ModJar withName(String other) {
        return other.equals(this.name) ? this : new ModJar(other, this.manifest, this.patches, this.nested.stream()
                .map(one -> one.withName(other + one.name.substring(this.name.length()))).toList(),
                this.nestedNotMods, this.accessWidener);
    }
}
