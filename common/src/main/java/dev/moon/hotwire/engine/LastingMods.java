package dev.moon.hotwire.engine;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.update.JarSwapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LastingMods {
    private static final Logger LOGGER = LoggerFactory.getLogger(LastingMods.class);
    private static volatile @Nullable LastingMods now;

    private final Path running;
    private final Path lasting;

    private Set<String> known;

    private LastingMods(Path running, Path lasting) {
        this.running = running;
        this.lasting = lasting;
        Set<String> first = list(running);
        this.known = first == null ? Set.of() : first;
    }

    public static synchronized void open(Path mods) {
        Path lasting = find(mods);
        now = lasting == null ? null : new LastingMods(mods, lasting);
        if (lasting != null) {
            LOGGER.info("[Hotwire] the game runs from a copy of its mods folder; changes are made in {} too",
                    lasting.getFileName());
        }
    }

    public static boolean isOutOfReach(Path mods) {
        if (find(mods) != null) {
            return false;
        }
        try {
            Class.forName("com.moulberry.pandora.LaunchWrapper", false, ClassLoader.getSystemClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    static @Nullable Path find(Path mods) {
        Path kept = JarSwapper.findLasting(mods);
        return !kept.equals(mods) && Files.isWritable(kept) ? kept : null;
    }

    public static synchronized void sync() {
        LastingMods at = now;
        if (at != null) {
            at.mirror();
        }
    }

    public static void syncSoon() {
        if (now != null) {
            Thread.ofPlatform().daemon().name("hotwire-kept-mods").start(LastingMods::sync);
        }
    }

    public static synchronized void close() {
        sync();
    }

    private void mirror() {
        Set<String> seen = list(this.running);

        if (seen == null) {
            return;
        }
        try {
            for (String name : seen) {
                Path to = this.lasting.resolve(name);
                if (!this.known.contains(name) && !Files.exists(to)) {
                    Path other = DisabledJars.findNow(to);
                    if (other != null && !seen.contains(String.valueOf(other.getFileName()))) {
                        AtomicFiles.rename(other, to);
                    }
                    Path from = this.running.resolve(name);
                    if (!Files.exists(to) || Files.mismatch(from, to) >= 0) {
                        AtomicFiles.copy(from, to);
                    }
                    LOGGER.info("[Hotwire] {} is in {} too", name, this.lasting.getFileName());
                }
            }
            for (String name : findGone(this.running, this.known, seen)) {
                if (AtomicFiles.deleteIfExists(this.lasting.resolve(name))) {
                    LOGGER.info("[Hotwire] {} left {} too", name, this.lasting.getFileName());
                }
            }
            this.known = seen;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the kept mods folder could not be given a change", e);
        }
    }

    static List<String> findGone(Path running, Set<String> known, Set<String> seen) {
        List<String> gone = new ArrayList<>();
        for (String name : known) {
            Path there = seen.contains(name) ? null : DisabledJars.findNow(running.resolve(name));
            if (!seen.contains(name) && (there == null || seen.contains(String.valueOf(there.getFileName())))) {
                gone.add(name);
            }
        }
        return gone;
    }

    private static @Nullable Set<String> list(Path folder) {
        Set<String> names = new HashSet<>();
        try (Stream<Path> files = Files.list(folder)) {
            files.filter(Files::isRegularFile).map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".jar") || name.endsWith(".jar" + DisabledJars.SUFFIX))
                    .forEach(names::add);
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] {} could not be listed: {}", folder, e.toString());
            return null;
        }
        return names;
    }
}
