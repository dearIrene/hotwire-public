package dev.moon.hotwire.update;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public record UpdateFolders(Path mods, Path queueFile, Path staging, Path replaced, Path swapper) {
    public static UpdateFolders ofMods(Path mods) {
        return ofMods(mods, findBeside(mods));
    }

    public static UpdateFolders ofMods(Path mods, Path apart) {
        Path hotwire = findBeside(mods);
        return new UpdateFolders(mods, hotwire.resolve("updates.json"), hotwire.resolve("staging"),
                apart.resolve("replaced"), apart.resolve("swapper"));
    }

    public Path liveCopies() {
        return this.staging.resolve("live");
    }

    public static Path findBeside(Path mods) {
        Path folder = mods.toAbsolutePath().normalize();
        Path beside = folder.getParent();
        return (beside == null ? folder : beside).resolve("hotwire");
    }

    public Path removedJars() {
        return JarSwapper.findRemovedJars(this.replaced);
    }

    public Path swapperJar() {
        return this.swapper.resolve("hotwire-" + ProcessHandle.current().pid() + ".jar");
    }

    public Path swapperLog() {
        return this.swapper.resolve("swapper-" + ProcessHandle.current().pid() + ".log");
    }

    public List<Path> swapperLibraries() {
        long pid = ProcessHandle.current().pid();
        return Stream.of("gson-", "slf4j-", "loader-").map(name -> this.swapper.resolve(name + pid + ".jar")).toList();
    }

    public Path swapperFolders() {
        return this.swapper.resolve(JarSwapper.FOLDERS + ProcessHandle.current().pid() + ".txt");
    }

    public Set<Path> swapperFiles() {
        Set<Path> files = new HashSet<>(this.swapperLibraries());
        files.addAll(List.of(this.swapperJar(), this.swapperLog(), this.swapperFolders()));
        return files;
    }
}
