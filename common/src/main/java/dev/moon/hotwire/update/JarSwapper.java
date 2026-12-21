package dev.moon.hotwire.update;

import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class JarSwapper {
    private static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true,
            StandardCharsets.UTF_8);

    private static void print(String line) {
        OUT.println(LocalTime.now(ZoneId.systemDefault()).withNano(0) + " " + line);
    }

    static final int MOVE_TRIES = 5;

    private static final String DISABLED = ".disabled";

    private record Move(Path from, Path to, boolean linked) {
    }

    private JarSwapper() {
    }

    static final String FOLDERS = "folders-";

    public static void main(String[] args) throws IOException, InterruptedException {
        long pid = Long.parseLong(args[0]);

        print("waiting for the game " + pid);
        List<String> folders = Files.readAllLines(Path.of(FOLDERS + pid + ".txt"));
        Path queueFile = Path.of(folders.get(0));
        Path mods = Path.of(folders.get(1));
        Path replaced = Path.of(folders.get(2));
        Optional<ProcessHandle> game = ProcessHandle.of(pid);
        if (game.isPresent()) {
            game.get().onExit().join();
        }
        UpdateQueue queue = new UpdateQueue(queueFile);
        print("the game ended; " + queue.getEntries().size() + " queued for " + findLasting(mods));
        boolean isStuck = swap(queue, findLasting(mods), replaced);
        for (int tried = 1; isStuck && tried < MOVE_TRIES; tried++) {
            Thread.sleep(1000);
            isStuck = swap(queue, findLasting(mods), replaced);
        }
        if (isStuck) {
            print("the jars could not be moved after " + MOVE_TRIES + " tries");
        }
        print(queue.getEntries().size() + " still queued");
        boolean revertsLeft = revert(queue, findLasting(mods), replaced);
        for (int tried = 1; revertsLeft && tried < MOVE_TRIES; tried++) {
            Thread.sleep(1000);
            revertsLeft = revert(queue, findLasting(mods), replaced);
        }
        boolean inUseLeft = moveInUse(queue, findLasting(mods), replaced);
        for (int tried = 1; inUseLeft && tried < MOVE_TRIES; tried++) {
            Thread.sleep(1000);
            inUseLeft = moveInUse(queue, findLasting(mods), replaced);
        }

        if (queue.getEntries().isEmpty() && !queue.isUnread()) {
            PendingChanges.clean(Path.of(folders.get(3)), Set.of());
        }
    }

    public static Path findLasting(Path mods) {
        Path game = mods.toAbsolutePath().normalize().getParent();
        Path instance = game == null ? null : game.getParent();
        Path kept = instance == null ? null : instance.resolve("original_mods");
        return kept != null && Files.isDirectory(kept) ? kept : mods;
    }

    static boolean swap(UpdateQueue queue, Path mods, Path replaced) throws IOException {
        List<UpdateQueue.Entry> read = queue.getEntries();
        List<UpdateQueue.Entry> entries = dropUndoable(queue, read, mods);
        Map<String, String> stuck = new LinkedHashMap<>();
        for (UpdateQueue.Entry entry : entries) {
            String reason = findChange(entry, mods);
            if (!reason.isEmpty()) {
                print(entry.name() + " " + entry.toVersion() + " waits: " + reason);
                stuck.put(entry.modId(), reason);
            }
        }
        if (!stuck.isEmpty()) {
            holdTied(entries, stuck);
        }
        List<UpdateQueue.Entry> left = new ArrayList<>();
        List<UpdateQueue.Entry> free = new ArrayList<>();
        for (UpdateQueue.Entry entry : entries) {
            String reason = stuck.get(entry.modId());
            if (reason == null) {
                free.add(entry);
            } else {
                left.add(entry.withReason(reason));
            }
        }
        List<UpdateQueue.Entry> failed = free.isEmpty() ? List.of() : moveAll(queue, read, free, left, mods,
                replaced);
        if (free.isEmpty() || !failed.isEmpty()) {
            left.addAll(failed);
            queue.replace(read, left);
        }

        PendingChanges.trimReplaced(queue, replaced, PendingChanges.OLD_VERSIONS);
        return !failed.isEmpty();
    }

    static List<UpdateQueue.Entry> dropUndoable(UpdateQueue queue, List<UpdateQueue.Entry> read, Path mods)
            throws IOException {
        List<UpdateQueue.Entry> still = new ArrayList<>();
        for (UpdateQueue.Entry entry : read) {
            Path staged = Path.of(entry.stagedJar());
            Path running = findRunning(entry, mods);
            boolean gone = !Files.exists(staged);

            boolean replaced = !gone && running == null && !entry.runningJar().isEmpty();
            boolean done = !gone && running != null && FileHashes.findSha256(running).equals(entry.stagedSha256());
            if (gone || replaced || done) {
                String why = "the mods folder has it already";
                if (gone) {
                    why = "its new jar is gone (" + staged + ")";
                } else if (replaced) {
                    why = "the jar it was to replace (" + entry.runningJar() + ") is no longer in the mods folder";
                }
                print(entry.name() + " " + entry.toVersion() + " leaves the queue: " + why);
            } else {
                still.add(entry);
            }
        }
        if (still.size() != read.size()) {
            queue.replace(read, still);
        }
        return still;
    }

    private static void holdTied(List<UpdateQueue.Entry> entries, Map<String, String> stuck) {
        Map<String, Set<String>> needs = new HashMap<>();
        for (UpdateQueue.Entry entry : entries) {
            ModManifest manifest = JarLookup.findManifest(Path.of(entry.stagedJar()));
            needs.put(entry.modId(), manifest == null ? Set.of()
                    : manifest.getRelation(ModManifest.Relation.DEPENDS).keySet());
        }
        boolean grew = true;
        while (grew) {
            grew = false;
            for (UpdateQueue.Entry entry : entries) {
                String id = entry.modId();
                if (stuck.containsKey(id)) {
                    continue;
                }
                for (String other : List.copyOf(stuck.keySet())) {
                    if (needs.getOrDefault(id, Set.of()).contains(other)
                            || needs.getOrDefault(other, Set.of()).contains(id)) {
                        stuck.put(id, "it goes in together with " + other + ", whose jar could not be put in place");
                        grew = true;
                        break;
                    }
                }
            }
        }
    }

    private static List<UpdateQueue.Entry> moveAll(UpdateQueue queue, List<UpdateQueue.Entry> read,
            List<UpdateQueue.Entry> entries, List<UpdateQueue.Entry> stuck, Path mods, Path replaced) {
        List<Move> moved = new ArrayList<>();
        List<UpdateQueue.ReplacedJar> records = new ArrayList<>(queue.getReplaced());
        List<UpdateQueue.AppliedJar> placed = new ArrayList<>();
        try {
            Files.createDirectories(replaced);
            for (UpdateQueue.Entry entry : entries) {
                Path staged = Path.of(entry.stagedJar()).toAbsolutePath();
                PlacedJar put = moveOne(entry, mods, replaced, moved);
                String aside = put.aside();
                placed.add(new UpdateQueue.AppliedJar(entry.modId(), entry.name(), entry.fromVersion(),
                        entry.toVersion(), put.file(), entry.stagedSha256(), aside == null ? "" : aside,
                        System.currentTimeMillis(), mods.toAbsolutePath().normalize().toString()));
                print(entry.name() + " " + entry.toVersion() + " is in" + (aside == null ? "" : ", " + aside
                        + " moved aside"));
                if (replaced.toAbsolutePath().equals(staged.getParent())) {
                    records.removeIf(record -> record.file().equals(String.valueOf(staged.getFileName())));
                }
                if (aside != null) {
                    records.removeIf(record -> record.file().equals(aside));
                    records.add(new UpdateQueue.ReplacedJar(entry.modId(), entry.name(), entry.fromVersion(), aside));
                }
            }
            queue.replaceAll(read, stuck, records, placed);
            return List.of();
        } catch (IOException e) {
            print("moving the jars failed, each goes back: " + e);
            putBack(moved);
            String reason = "the jars could not be moved: " + e.getMessage();
            return entries.stream().map(entry -> entry.withReason(reason)).toList();
        }
    }

    private static Path findTarget(Path staged, @Nullable Path running, Path mods) {
        if (running != null && isAppProfile(mods)) {
            return running;
        }
        boolean off = running != null && String.valueOf(running.getFileName()).endsWith(DISABLED);

        String name = staged.getFileName() + (off ? DISABLED : "");
        return running != null ? running.resolveSibling(name) : mods.resolve(name);
    }

    private static String nameIn(Path mods, Path jar) {
        return String.valueOf(mods.toAbsolutePath().normalize().relativize(jar.toAbsolutePath().normalize()))
                .replace('\\', '/');
    }

    private static boolean isAppProfile(Path mods) {
        Path profile = mods.toAbsolutePath().getParent();
        Path profiles = profile == null ? null : profile.getParent();
        return profiles != null && profiles.getParent() != null && profiles.endsWith("profiles")
                && Files.isRegularFile(profiles.resolveSibling("app.db"));
    }

    private static String findChange(UpdateQueue.Entry entry, Path mods) {
        Path staged = Path.of(entry.stagedJar());
        Path running = findRunning(entry, mods);
        try {
            if (!Files.exists(staged)) {
                return "the new jar is no longer at " + staged;
            }
            if (!FileHashes.findSha256(staged).equals(entry.stagedSha256())) {
                return "the new jar changed after it was queued";
            }
            if (running != null && !FileHashes.findSha256(running).equals(entry.runningSha256())) {
                return "the running jar changed after the update was queued";
            }

            Path into = findTarget(staged, running, mods);
            if (Files.isRegularFile(into) && (running == null || !Files.isSameFile(into, running))
                    && !FileHashes.findSha256(into).equals(entry.stagedSha256())) {
                return "another jar named " + into.getFileName() + " is in the mods folder";
            }
            return "";
        } catch (IOException e) {
            return "the jars could not be read: " + e.getMessage();
        }
    }

    private static @Nullable Path findRunning(UpdateQueue.Entry entry, Path mods) {
        if (entry.runningJar().isEmpty()) {
            return null;
        }
        Path queued = Path.of(entry.runningJar());
        Path folder = mods.toAbsolutePath().normalize();

        if (queued.isAbsolute() && queued.normalize().startsWith(folder)) {
            Path there = queued.resolveSibling(stripDisabled(queued.getFileName()));
            Path thereOff = there.resolveSibling(there.getFileName() + DISABLED);
            if (Files.exists(there) || Files.exists(thereOff)) {
                return Files.exists(there) ? there : thereOff;
            }
        }
        String name = stripDisabled(queued.getFileName());
        Path running = mods.resolve(name);
        Path off = running.resolveSibling(running.getFileName() + DISABLED);
        if (Files.exists(running)) {
            return running;
        }
        return Files.exists(off) ? off : findBelow(mods, name, entry.runningSha256());
    }

    private static @Nullable Path findBelow(Path mods, String name, String sha256) {
        Path found = null;
        try (Stream<Path> below = Files.walk(mods, 6)) {
            for (Path jar : below.filter(Files::isRegularFile).toList()) {
                String file = String.valueOf(jar.getFileName());
                if ((file.equals(name) || file.equals(name + DISABLED)) && FileHashes.findSha256(jar).equals(sha256)) {
                    if (found != null) {
                        print(name + " lies under the mods folder more than once with the same bytes; none is taken");
                        return null;
                    }
                    found = jar;
                }
            }
        } catch (IOException | UncheckedIOException e) {
            print(name + " was not looked for under the mods folder: " + e);
        }
        return found;
    }

    private static String stripDisabled(Path file) {
        String name = String.valueOf(file);
        return name.endsWith(DISABLED) ? name.substring(0, name.length() - DISABLED.length()) : name;
    }

    private record PlacedJar(String file, @Nullable String aside) {
    }

    private static PlacedJar moveOne(UpdateQueue.Entry entry, Path mods, Path replaced, List<Move> moved)
            throws IOException {
        Path staged = Path.of(entry.stagedJar());
        Path running = findRunning(entry, mods);
        Path into = findTarget(staged, running, mods);
        if (running == null) {
            move(staged, into, moved);
            return new PlacedJar(nameIn(mods, into), null);
        }
        Path aside = replaced.resolve(stripDisabled(running.getFileName()));
        if (aside.toAbsolutePath().equals(staged.toAbsolutePath())) {
            Path swap = staged.resolveSibling(staged.getFileName() + ".swap");
            move(staged, swap, moved);
            staged = swap;
        }
        move(running, aside, moved);
        move(staged, into, moved);
        return new PlacedJar(nameIn(mods, into), String.valueOf(aside.getFileName()));
    }

    static Path findRemovedJars(Path replaced) {
        return replaced.resolveSibling("taken-out");
    }

    static boolean revert(UpdateQueue queue, Path mods, Path replaced) throws IOException {
        List<UpdateQueue.AppliedJar> reverts = queue.getReverts();
        if (reverts.isEmpty()) {
            return false;
        }
        Path removedJars = findRemovedJars(replaced);
        List<Move> moved = new ArrayList<>();
        List<UpdateQueue.ReplacedJar> records = new ArrayList<>(queue.getReplaced());
        try {
            Files.createDirectories(removedJars);

            for (UpdateQueue.AppliedJar one : reverts.reversed()) {
                Path on = mods.resolve(stripDisabled(Path.of(one.file()))).normalize();
                Path off = on.resolveSibling(on.getFileName() + DISABLED);
                Path now = Files.exists(on) ? on : Files.exists(off) ? off : null;
                Path aside = one.aside().isEmpty() ? null : replaced.resolve(one.aside());
                if (aside != null && !Files.isRegularFile(aside)) {
                    print(one.name() + " " + one.toVersion() + " is not taken back out: " + one.fromVersion()
                            + " is no longer aside to come back");
                    continue;
                }
                if (now == null || !FileHashes.findSha256(now).equals(one.sha256())) {
                    print(one.name() + " " + one.toVersion() + " is not taken back out: " + (now == null
                            ? "its jar is no longer in the mods folder" : "its jar changed since it was put in"));
                    continue;
                }
                setAside(now, removedJars.resolve(on.getFileName()), moved);
                Path old = one.aside().isEmpty() ? null : replaced.resolve(one.aside());
                if (old != null && Files.isRegularFile(old)) {
                    boolean wasOff = now.equals(off);
                    move(old, on.resolveSibling(one.aside() + (wasOff ? DISABLED : "")), moved);
                    records.removeIf(record -> record.file().equals(one.aside()));
                    print(one.name() + " " + one.toVersion() + " is taken back out, " + one.fromVersion() + " is back");
                } else {
                    print(one.name() + " " + one.toVersion() + " is taken back out");
                }
            }
            queue.finishReverts(reverts, records);
            return false;
        } catch (IOException e) {
            print("taking the jars back out failed, each goes back: " + e);
            putBack(moved);
            return true;
        }
    }

    private static boolean isPlaced(UpdateQueue queue, Path mods, Path jar) throws IOException {
        String hash = FileHashes.findSha256(jar);
        return queue.getApplied().stream().anyMatch(one -> one.isIn(mods)
                && one.file().equals(String.valueOf(jar.getFileName())) && one.sha256().equals(hash));
    }

    static boolean moveInUse(UpdateQueue queue, Path given, Path replaced) throws IOException {
        Path mods = given.toAbsolutePath().normalize();
        boolean failed = false;
        for (boolean removal : new boolean[] {false, true}) {
            for (String file : queue.getInUse(removal)) {
                Path jar = mods.resolve(file).normalize();
                try {
                    if (!mods.equals(jar.getParent())) {
                        print(file + " is not a jar of the mods folder; left");
                    } else if (Files.exists(jar) && removal && isPlaced(queue, mods, jar)) {
                        print(file + " was put in at this close; it stays");
                    } else if (Files.exists(jar) && removal) {
                        Path out = findRemovedJars(replaced);
                        Files.createDirectories(out);
                        setAside(jar, out.resolve(file), new ArrayList<>());
                        print(file + " left the mods folder for " + out);
                    } else if (Files.exists(jar) && !Files.exists(mods.resolve(file + DISABLED))) {
                        Files.move(jar, mods.resolve(file + DISABLED));
                        print(file + " is off: it has the off mark now");
                    }
                    queue.dropInUse(file);
                } catch (IOException e) {
                    failed = true;
                    print(file + " could not be moved: " + e);
                }
            }
        }
        return failed;
    }

    private static void setAside(Path from, Path to, List<Move> moved) throws IOException {
        if (Files.exists(to) && !Files.isSameFile(from, to)) {
            int number = 1;
            Path older = to.resolveSibling(to.getFileName() + "." + number);
            while (Files.exists(older)) {
                older = to.resolveSibling(to.getFileName() + "." + ++number);
            }
            move(to, older, moved);
        }
        move(from, to, moved);
    }

    private static void move(Path from, Path to, List<Move> moved) throws IOException {
        boolean linked = Files.exists(to) && Files.isSameFile(from, to);
        if (linked) {
            Files.delete(from);
        } else {
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException otherDisk) {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
                if (Files.exists(from)) {
                    Files.deleteIfExists(to);
                    throw new FileSystemException(from.toString(), to.toString(), "it stayed after its move");
                }
            }
        }
        moved.add(new Move(from, to, linked));
    }

    private static void putBack(List<Move> moved) {
        for (Move move : moved.reversed()) {
            try {
                if (move.linked()) {
                    Files.copy(move.to(), move.from());
                } else {
                    Files.move(move.to(), move.from());
                }
            } catch (IOException e) {
                print(move.to() + " could not go back to " + move.from() + ": " + e);
            }
        }
    }
}
