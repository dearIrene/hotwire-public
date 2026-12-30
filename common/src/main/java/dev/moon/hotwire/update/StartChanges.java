package dev.moon.hotwire.update;

import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.JarWalk;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jar.ZipBudget;
import dev.moon.hotwire.ui.Lang;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class StartChanges {
    public static final String HOTWIRE = "hotwire";

    private static final Pattern FRAME = Pattern.compile("\\bat (?:[\\w.]+//)?([\\w.$]+)\\.[\\w$<>]+\\(");

    private static final Pattern NAMED_MOD = Pattern.compile("provided by '([\\w.-]+)'"
            + "|(?:[Ff]ail|Exception|Error)[^\\n]*from mod ([\\w.-]+)|from mod ([\\w.-]+)[^\\n]*[Ff]ail");

    private StartChanges() {
    }

    public record Offer(List<UpdateQueue.AppliedJar> suspected, boolean named, List<UpdateQueue.AppliedJar> back,
            @Nullable String blamed) {
        public boolean isOwn() {
            return this.suspected.stream().anyMatch(one -> one.modId().equals(HOTWIRE));
        }
    }

    public static @Nullable Offer find(UpdateQueue queue, Path mods, Path replaced, String evidence) {
        List<UpdateQueue.AppliedJar> changed = new ArrayList<>();
        for (UpdateQueue.AppliedJar one : queue.getApplied()) {
            if (one.isIn(mods) && isAsPutIn(mods.resolve(one.file()), one.sha256())
                    && (one.aside().isEmpty() || Files.isRegularFile(replaced.resolve(one.aside())))) {
                changed.add(one);
            }
        }
        if (changed.isEmpty()) {
            return null;
        }
        Set<String> frames = new HashSet<>();
        Matcher frame = FRAME.matcher(evidence);
        while (frame.find()) {
            frames.add(frame.group(1));
        }
        List<UpdateQueue.AppliedJar> suspected = new ArrayList<>();
        for (UpdateQueue.AppliedJar one : changed) {
            if (isNamed(one.modId(), evidence) || hasClassOf(mods.resolve(one.file()), frames)) {
                suspected.add(one);
            }
        }
        boolean named = !suspected.isEmpty();

        String blamed = null;
        Matcher other = NAMED_MOD.matcher(evidence);
        if (!named && other.find()) {
            blamed = other.group(1) != null ? other.group(1) : other.group(2) != null ? other.group(2)
                    : other.group(3);
        }
        if (!named) {
            suspected.addAll(changed);
        }
        return new Offer(List.copyOf(suspected), named, withTied(suspected, changed, mods, replaced), blamed);
    }

    public static @Nullable Path findNamedOff(Path mods, String missing, Predicate<String> there,
            BiPredicate<String, String> newer) {
        Set<String> wanted = Set.of(missing.substring(0, missing.length() - ".class".length()).replace('/', '.'));
        List<Path> off;
        try (Stream<Path> listed = Files.list(mods)) {
            off = listed.filter(file -> file.toString().endsWith(".jar.disabled")).toList();
        } catch (IOException | UncheckedIOException e) {
            return null;
        }
        Path found = null;
        ModManifest best = null;
        for (Path file : off) {
            ModManifest manifest = JarLookup.findManifest(file);
            if (manifest == null || there.test(manifest.id()) || !hasClassOf(file, wanted)) {
                continue;
            }
            if (best != null && !best.id().equals(manifest.id())) {
                return null;
            }
            if (best == null || newer.test(manifest.version(), best.version())) {
                best = manifest;
                found = file;
            }
        }
        return found;
    }

    private static boolean isAsPutIn(Path jar, String sha256) {
        try {
            return Files.isRegularFile(jar) && FileHashes.findSha256(jar).equals(sha256);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static boolean isNamed(String id, String evidence) {
        String quoted = Pattern.quote(id);
        return Pattern.compile("(?:provided by '|from mod |[(\\[]|\\$)" + quoted + "(?:'|[)\\]$]|(?![\\w.-]))")
                .matcher(evidence).find();
    }

    private static boolean hasClassOf(Path jar, Set<String> frames) {
        if (frames.isEmpty()) {
            return false;
        }

        try {
            return JarWalk.walk(jar, (name, depth) -> depth == 0 && name.startsWith("META-INF/jars/")
                    && name.endsWith(".jar"), new ZipBudget(), (name, depth, bytes) -> name.endsWith(".class")
                    && frames.contains(name.substring(0, name.length() - ".class".length()).replace('/', '.')));
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static List<UpdateQueue.AppliedJar> withTied(List<UpdateQueue.AppliedJar> suspected,
            List<UpdateQueue.AppliedJar> changed, Path mods, Path replaced) {
        List<Path> rest = new ArrayList<>(listJars(mods));
        for (UpdateQueue.AppliedJar one : changed) {
            rest.remove(mods.resolve(one.file()));
        }
        SwapTies ties = new SwapTies(rest, mods);
        for (UpdateQueue.AppliedJar one : changed) {
            ties.addBack(one, mods.resolve(one.file()), one.aside().isEmpty() ? null : replaced.resolve(one.aside()));
        }
        List<UpdateQueue.AppliedJar> back = new ArrayList<>(suspected);
        boolean grew = true;
        while (grew) {
            grew = back.addAll(changed.stream().filter(one -> !back.contains(one) && back.stream()
                    .anyMatch(gone -> !ties.startsBeside(gone.modId(), one.modId()))).toList());
        }

        return changed.stream().filter(back::contains).toList();
    }

    static List<Path> listJars(Path mods) {
        try (Stream<Path> listed = Files.list(mods)) {
            return listed.filter(file -> file.toString().endsWith(".jar")).toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }

    public static String describe(Offer offer) {
        StringBuilder said = new StringBuilder();
        if (offer.isOwn()) {
            said.append(Lang.get("hotwire.start_revert.own"));
        } else if (offer.blamed() != null) {
            said.append(Lang.get("hotwire.start_revert.other", offer.blamed()));
            said.append('\n').append(list(offer.suspected()));
        } else if (offer.named() && offer.suspected().size() == 1) {
            UpdateQueue.AppliedJar one = offer.suspected().getFirst();
            said.append(Lang.get(one.aside().isEmpty() ? "hotwire.start_revert.added"
                    : "hotwire.start_revert.updated", one.name(), one.toVersion()));
            said.append('\n').append('\n').append(Lang.get("hotwire.start_revert.not_hotwire", one.name()));
        } else {
            said.append(Lang.get(offer.named() ? "hotwire.start_revert.several" : "hotwire.start_revert.unnamed"));
            said.append('\n').append(list(offer.suspected()));
            said.append('\n').append('\n').append(Lang.get(offer.named() ? "hotwire.start_revert.not_hotwire_several"
                    : "hotwire.start_revert.probably"));
        }
        List<UpdateQueue.AppliedJar> along = offer.back().stream().filter(one -> !offer.suspected().contains(one))
                .toList();
        if (!along.isEmpty()) {
            said.append('\n').append('\n').append(Lang.get("hotwire.start_revert.along")).append('\n')
                    .append(list(along));
        }
        return said.toString();
    }

    private static String list(List<UpdateQueue.AppliedJar> jars) {
        StringBuilder lines = new StringBuilder();
        for (UpdateQueue.AppliedJar one : jars) {
            lines.append(lines.isEmpty() ? "" : "\n").append("  ").append(Lang.get(one.aside().isEmpty()
                    ? "hotwire.start_revert.line_added" : "hotwire.start_revert.line_updated", one.name(),
                    one.fromVersion(), one.toVersion()));
        }
        return lines.toString();
    }
}
