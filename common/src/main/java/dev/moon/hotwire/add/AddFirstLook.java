package dev.moon.hotwire.add;

import dev.moon.hotwire.engine.LoadedMods;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.JarKind;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.JarView;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.redefine.ClassBytes;
import dev.moon.hotwire.ui.Lang;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.ModDependency;
import org.jspecify.annotations.Nullable;

public final class AddFirstLook {
    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+(?:\\.\\d+)?");
    private static final byte[] GAME = "net/minecraft/".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] INTERMEDIARY = "class_".getBytes(StandardCharsets.ISO_8859_1);
    private static final Pattern GAME_CLASS = Pattern.compile("net/minecraft/(?:(class_\\d+)|[a-z_]+/[A-Za-z_$/]*)");

    private AddFirstLook() {
    }

    public static Optional<String> findRefusal(Path file) {
        return findRefusal(file, new JarView(file));
    }

    static Optional<String> findRefusal(Path file, JarView jar) {
        String name = String.valueOf(file.getFileName()).replaceFirst("(?i)\\.(jar|zip)$", "");
        JarKind kind = JarKind.of(file);
        @Nullable String other = switch (kind) {
            case FABRIC -> null;
            case FORGE -> Lang.get("hotwire.add.other_loader", name, "Forge");
            case NEOFORGE -> Lang.get("hotwire.add.other_loader", name, "NeoForge");
            case QUILT -> Lang.get("hotwire.add.other_loader", name, "Quilt");
            case RESOURCE_PACK -> Lang.get("hotwire.add.resource_pack", name);
            case SHADER_PACK -> Lang.get("hotwire.add.shader_pack", name);
            case DATA_PACK -> Lang.get("hotwire.add.data_pack", name);
            case NOT_A_MOD -> Lang.get("hotwire.add.not_a_mod", name);

            case NOT_A_ZIP -> Lang.get(String.valueOf(file.getFileName()).toLowerCase(Locale.ROOT).endsWith(".jar")
                    ? "hotwire.add.damaged" : "hotwire.add.not_a_jar", name);
        };
        if (other != null) {
            return Optional.of(other);
        }
        ModManifest manifest = JarLookup.findManifest(file);
        if (manifest == null) {
            return Optional.empty();
        }
        Optional<String> refused = findForThisGame(manifest);
        if (refused.isEmpty()) {
            refused = findOtherNames(jar, manifest);
        }
        int running = Runtime.version().feature();
        int needed = refused.isPresent() ? 0 : NewerJava.find(file, manifest, running);
        return needed > 0 ? Optional.of(Lang.get("hotwire.add.newer_java", manifest.name(), needed, running))
                : refused;
    }

    private static Optional<String> findOtherNames(JarView jar, ModManifest manifest) {
        boolean intermediary = "intermediary".equals(
                FabricLoader.getInstance().getMappingResolver().getCurrentRuntimeNamespace());

        ClassLoader game = AddFirstLook.class.getClassLoader();
        Names names;
        try {
            names = readNames(jar.getOwnClasses().bytes().values(),
                    name -> intermediary && game.getResource(name + ".class") != null);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (intermediary && names == Names.OWN) {
            return Optional.of(Lang.get("hotwire.add.other_names", manifest.name(), "26.1 or newer"));
        }
        if (!intermediary && names == Names.INTERMEDIARY) {
            return Optional.of(Lang.get("hotwire.add.other_names", manifest.name(), "1.21.11 or older"));
        }
        return Optional.empty();
    }

    enum Names {
        OWN,
        INTERMEDIARY,
        BOTH_OR_NONE
    }

    static Names readNames(Collection<byte[]> classes, Predicate<String> isHere) {
        Map<String, Boolean> here = new HashMap<>();
        Names found = Names.BOTH_OR_NONE;
        for (byte[] bytes : classes) {
            for (int at = ClassBytes.find(bytes, GAME, 0); at >= 0; at = ClassBytes.find(bytes, GAME, at + 1)) {
                Names one = isIntermediary(bytes, at + GAME.length) ? Names.INTERMEDIARY : Names.OWN;

                if (one == found || (one == Names.OWN && !isOwnName(bytes, at, here, isHere))) {
                    continue;
                }
                if (found != Names.BOTH_OR_NONE) {
                    return Names.BOTH_OR_NONE;
                }
                found = one;
            }
        }
        return found;
    }

    private static boolean isIntermediary(byte[] bytes, int at) {
        int digit = at + INTERMEDIARY.length;
        return digit < bytes.length && bytes[digit] >= '0' && bytes[digit] <= '9'
                && Arrays.equals(bytes, at, digit, INTERMEDIARY, 0, INTERMEDIARY.length);
    }

    private static boolean isOwnName(byte[] bytes, int at, Map<String, Boolean> here, Predicate<String> isHere) {
        int end = at + GAME.length;
        while (end < bytes.length && (Character.isLetter(bytes[end]) || bytes[end] == '_' || bytes[end] == '$'
                || bytes[end] == '/')) {
            end++;
        }
        Matcher name = GAME_CLASS.matcher(new String(bytes, at, end - at, StandardCharsets.ISO_8859_1));
        return name.lookingAt() && !name.group().startsWith("net/minecraft/client/main/")
                && !name.group().startsWith("net/minecraft/server/Main")
                && !name.group().startsWith("net/minecraft/bundler/")
                && !here.computeIfAbsent(name.group().replaceFirst("[$].*", ""), isHere::test);
    }

    private static Optional<String> findForThisGame(ModManifest manifest) {
        Map<String, List<String>> needs = manifest.relations().getOrDefault(ModManifest.Relation.DEPENDS, Map.of());
        String game = findVersionOf("minecraft");
        List<String> minecraft = needs.getOrDefault("minecraft", List.of());
        if (game != null && !ModPolicy.satisfies(game, minecraft)) {
            Matcher wanted = VERSION.matcher(String.join(" ", minecraft));
            String made = wanted.find() ? wanted.group() : String.join(" or ", minecraft);
            return Optional.of(Lang.get("hotwire.add.other_minecraft", manifest.name(), made, game));
        }
        String loader = findVersionOf("fabricloader");
        if (loader != null && !ModPolicy.satisfies(loader, needs.getOrDefault("fabricloader", List.of()))) {
            return Optional.of(Lang.get("hotwire.add.newer_loader", manifest.name()));
        }
        if (manifest.environment() == ModManifest.Environment.SERVER) {
            return Optional.of(Lang.get("hotwire.add.server_only", manifest.name()));
        }
        String[] broken = findBroken(manifest, AddFirstLook::findVersionOf);
        broken = broken != null ? broken : findBreaking(manifest);
        return broken == null ? Optional.empty()
                : Optional.of(Lang.get("hotwire.add.breaks", broken[0], broken[1], broken[2]));
    }

    static String @Nullable [] findBroken(ModManifest manifest, Function<String, @Nullable String> versionOf) {
        for (Map.Entry<String, List<String>> breaks : manifest.getRelation(ModManifest.Relation.BREAKS).entrySet()) {
            String has = versionOf.apply(breaks.getKey());
            if (has != null && ModPolicy.isNamedBy(has, breaks.getValue())) {
                return new String[] {manifest.name(), breaks.getKey(), has};
            }
        }
        return null;
    }

    static String @Nullable [] findBrokenAmong(Collection<ModManifest> coming) {
        Map<String, String> versions = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (ModManifest one : coming) {
            versions.put(one.id(), one.version());
            names.put(one.id(), one.name());
            one.provides().forEach(id -> versions.putIfAbsent(id, one.version()));
            one.provides().forEach(id -> names.putIfAbsent(id, one.name()));
        }
        for (ModManifest one : coming) {
            String[] broken = findBroken(one, id -> id.equals(one.id()) || one.provides().contains(id) ? null
                    : versions.get(id));
            if (broken != null) {
                broken[1] = names.getOrDefault(broken[1], broken[1]);
                return broken;
            }
        }
        return null;
    }

    public static Optional<String> findRefusalWithQueued(ModManifest coming, Collection<Path> queued) {
        List<ModManifest> together = new ArrayList<>();
        for (Path jar : queued) {
            ModManifest one = JarLookup.findManifest(jar);
            if (one != null && !one.id().equals(coming.id())) {
                together.add(one);
            }
        }
        together.add(coming);
        String[] broken = findBrokenAmong(together);
        return broken == null ? Optional.empty()
                : Optional.of(Lang.get("hotwire.add.breaks", broken[0], broken[1], broken[2]));
    }

    static @Nullable String findTwice(Collection<ModManifest> asked) {
        Set<String> seen = new HashSet<>();
        for (ModManifest one : asked) {
            if (!seen.add(one.id())) {
                return one.id();
            }
        }
        return null;
    }

    static Optional<String> findBreaksOf(ModManifest nested) {
        String[] broken = findBroken(nested, AddFirstLook::findVersionOf);
        broken = broken != null ? broken : findBreaking(nested);
        return broken == null ? Optional.empty()
                : Optional.of(Lang.get("hotwire.add.breaks", broken[0], broken[1], broken[2]));
    }

    static String findConflictWarning(Path jar) {
        ModManifest manifest = JarLookup.findManifest(jar);
        if (manifest == null) {
            return "";
        }
        List<String> said = new ArrayList<>();
        manifest.getRelation(ModManifest.Relation.CONFLICTS).forEach((other, ranges) -> {
            String has = findVersionOf(other);
            if (has != null && ModPolicy.isNamedBy(has, ranges)) {
                said.add(Lang.get("hotwire.add.conflicts", manifest.name(), findNameOf(other), has));
            }
        });
        try {
            Version version = Version.parse(manifest.version());
            for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
                for (ModDependency dependency : mod.getMetadata().getDependencies()) {
                    if (dependency.getKind() == ModDependency.Kind.CONFLICTS && dependency.matches(version)
                            && (dependency.getModId().equals(manifest.id())
                            || manifest.provides().contains(dependency.getModId()))) {
                        said.add(Lang.get("hotwire.add.conflicts", mod.getMetadata().getName(), manifest.name(),
                                manifest.version()));
                    }
                }
            }
        } catch (VersionParsingException e) {
        }
        return String.join(" ", said);
    }

    private static String findNameOf(String id) {
        return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getName()).orElse(id);
    }

    private static String @Nullable [] findBreaking(ModManifest manifest) {
        Version version;
        try {
            version = Version.parse(manifest.version());
        } catch (VersionParsingException e) {
            return null;
        }
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            for (ModDependency dependency : mod.getMetadata().getDependencies()) {
                if (dependency.getKind() == ModDependency.Kind.BREAKS && dependency.matches(version)
                        && (dependency.getModId().equals(manifest.id())
                        || manifest.provides().contains(dependency.getModId()))) {
                    return new String[] {mod.getMetadata().getName(), manifest.name(), manifest.version()};
                }
            }
        }
        return null;
    }

    private static @Nullable String findVersionOf(String id) {
        return LoadedMods.findVersion(id);
    }
}
