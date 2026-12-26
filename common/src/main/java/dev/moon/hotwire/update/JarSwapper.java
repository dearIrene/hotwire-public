package dev.moon.hotwire.update;

import dev.moon.hotwire.config.Disk;
import dev.moon.hotwire.jar.FileHashes;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class JarSwapper {
    private static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true,
            StandardCharsets.UTF_8);

    private static void print(String line) {
        if (PRINTED.add(line)) {
            OUT.println(LocalTime.now(ZoneId.systemDefault()).withNano(0) + " " + line);
        }
    }

    private static final Set<String> PRINTED = ConcurrentHashMap.newKeySet();

    private static final Duration MOST_WAIT = Duration.ofMinutes(1);

    private static final Duration START_WAIT = Duration.ofSeconds(3);

    private static final int BACK_TRIES = 40;

    private static final String NOT_MOVED = "the jars could not be moved: ";

    private static final String DISABLED = ".disabled";

    private static final String STEPPED_OUT = ".stepped-out";

    record Move(Path from, Path to, boolean linked, @Nullable Path aside) {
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
        Instant ended = Instant.now();
        UpdateQueue queue = new UpdateQueue(queueFile);
        print("the game ended; " + queue.getEntries().size() + " queued for " + findLasting(mods));
        List<String> inUse;

        try (Alone alone = Alone.wait(replaced, MOST_WAIT)) {
            print(alone.isHeld() ? "moving" : "another swapper is still at it");
            inUse = moveInRounds(queue, mods, replaced, () -> waitForNextTry(ended));
        }

        for (UpdateQueue.Entry entry : queue.getEntries()) {
            print(entry.name() + " " + entry.toVersion() + " waits: " + (entry.reason().isEmpty()
                    ? "the queue could not be written" : entry.reason()));
        }
        inUse.forEach(JarSwapper::print);
        print(queue.getEntries().size() + " still queued");

        if (queue.getEntries().isEmpty() && !queue.isUnread()) {
            PendingChanges.clean(Path.of(folders.get(3)), Set.of());
        }
    }

    static List<String> moveInRounds(UpdateQueue queue, Path mods, Path replaced, BooleanSupplier goOn)
            throws IOException {
        while (true) {
            Path folder = findLasting(mods);
            boolean left = swap(queue, folder, replaced);
            left |= revert(queue, folder, replaced);
            List<String> inUse = moveInUse(queue, folder, replaced);
            if ((!left && inUse.isEmpty()) || !goOn.getAsBoolean()) {
                return inUse;
            }
        }
    }

    private static boolean waitForNextTry(Instant ended) {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (Instant.now().isAfter(ended.plus(MOST_WAIT))) {
            return false;
        }
        try {
            Optional<String> other = ProcessHandle.allProcesses().map(ProcessHandle::info)
                    .filter(info -> info.startInstant().filter(ended::isBefore).isPresent())
                    .flatMap(info -> info.command().stream()).filter(JarSwapper::isJava).findFirst();
            other.ifPresent(java -> print("a new Java has started (" + java + "): what is left is for the next close"));
            return other.isEmpty();
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static boolean isJava(String command) {
        return String.valueOf(Path.of(command).getFileName()).toLowerCase(Locale.ROOT).contains("java");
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
        boolean again = false;
        for (UpdateQueue.Entry entry : entries) {
            String reason;
            try {
                reason = findChange(queue, entry, mods);
            } catch (IOException e) {
                reason = "the jars could not be read: " + e.getMessage();
                again = true;
            }
            if (!reason.isEmpty()) {
                stuck.put(entry.modId(), reason);
            }
        }
        Map<String, PlacedJar> placed = new LinkedHashMap<>();
        SwapTies ties = stuck.isEmpty() ? null : readTies(queue, entries, placed, mods);
        if (ties != null) {
            holdTied(entries, stuck, placed, ties);
        }

        List<UpdateQueue.Entry> order = new ArrayList<>(entries);
        order.sort(Comparator.comparing(entry -> !entry.reason().startsWith(NOT_MOVED)));
        for (UpdateQueue.Entry entry : order) {
            if (stuck.containsKey(entry.modId())) {
                continue;
            }
            List<Move> moves = new ArrayList<>();
            try {
                placed.put(entry.modId(), moveOne(queue, entry, mods, replaced, moves));
            } catch (IOException e) {
                print("moving " + entry.name() + " " + entry.toVersion() + " failed: " + e);
                putBack(moves);
                stuck.put(entry.modId(), NOT_MOVED + e.getMessage());
                again = true;
                ties = ties == null ? readTies(queue, entries, placed, mods) : ties;
                holdTied(entries, stuck, placed, ties);
            }
        }
        again |= !writeQueue(queue, read, entries, stuck, placed, mods, replaced);

        PendingChanges.trimReplaced(queue, replaced, PendingChanges.OLD_VERSIONS);
        return again;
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

    private static SwapTies readTies(UpdateQueue queue, List<UpdateQueue.Entry> entries,
            Map<String, PlacedJar> placed, Path mods) {
        SwapTies ties = new SwapTies(List.of(), mods);
        for (UpdateQueue.Entry entry : entries) {
            PlacedJar in = placed.get(entry.modId());
            Path now = in != null ? in.aside() : findRunning(entry, mods);
            Path next = in != null ? in.into() : Path.of(entry.stagedJar());
            boolean off = isOff(queue, in != null ? next : now);
            ties.add(entry, now, off ? null : next);
        }
        return ties;
    }

    private static void holdTied(List<UpdateQueue.Entry> entries, Map<String, String> stuck,
            Map<String, PlacedJar> placed, SwapTies ties) {
        boolean grew = true;
        while (grew) {
            grew = false;
            for (UpdateQueue.Entry entry : entries) {
                String id = entry.modId();
                Optional<String> other = stuck.containsKey(id) ? Optional.empty()
                        : stuck.keySet().stream().filter(one -> !ties.startsBeside(id, one)).findFirst();
                if (other.isEmpty()) {
                    continue;
                }
                PlacedJar in = placed.get(id);
                if (in != null && !takeOut(in)) {
                    ties.forget(id);
                    continue;
                }
                placed.remove(id);
                stuck.put(id, "it goes in together with " + other.get() + ", whose jar could not be put in place");
                grew = true;
            }
        }
    }

    private static boolean writeQueue(UpdateQueue queue, List<UpdateQueue.Entry> read, List<UpdateQueue.Entry> entries,
            Map<String, String> stuck, Map<String, PlacedJar> placed, Path mods, Path replaced) {
        List<UpdateQueue.Entry> left = new ArrayList<>();
        List<UpdateQueue.ReplacedJar> records = new ArrayList<>(queue.getReplaced());
        List<UpdateQueue.AppliedJar> applied = new ArrayList<>();
        List<String> said = new ArrayList<>();
        for (UpdateQueue.Entry entry : entries) {
            PlacedJar in = placed.get(entry.modId());
            if (in == null) {
                left.add(entry.withReason(stuck.getOrDefault(entry.modId(), entry.reason())));
                continue;
            }
            Path staged = Path.of(entry.stagedJar()).toAbsolutePath();
            String aside = in.aside() == null ? "" : String.valueOf(in.aside().getFileName());
            applied.add(new UpdateQueue.AppliedJar(entry.modId(), entry.name(), entry.fromVersion(),
                    entry.toVersion(), nameIn(mods, in.into()), entry.stagedSha256(), aside,
                    System.currentTimeMillis(), mods.toAbsolutePath().normalize().toString()));
            said.add(entry.name() + " " + entry.toVersion() + " is in" + (aside.isEmpty() ? "" : ", " + aside
                    + " moved aside"));
            if (replaced.toAbsolutePath().equals(staged.getParent())) {
                records.removeIf(record -> record.file().equals(String.valueOf(staged.getFileName())));
            }
            if (!aside.isEmpty()) {
                records.removeIf(record -> record.file().equals(aside));
                records.add(new UpdateQueue.ReplacedJar(entry.modId(), entry.name(), entry.fromVersion(), aside));
            }
        }
        if (placed.isEmpty() && left.equals(entries)) {
            return true;
        }
        try {
            queue.replaceAll(read, left, records, applied);
            said.forEach(JarSwapper::print);
            return true;
        } catch (IOException e) {
            print("writing the queue failed, each jar goes back: " + e);
            List.copyOf(placed.values()).reversed().forEach(JarSwapper::takeOut);
            return false;
        }
    }

    private static Path findTarget(UpdateQueue queue, Path staged, @Nullable Path running, Path mods) {
        if (running != null && isAppProfile(mods)) {
            return running;
        }

        String name = staged.getFileName() + (isOff(queue, running) ? DISABLED : "");
        return running != null ? running.resolveSibling(name) : mods.resolve(name);
    }

    private static boolean isOff(UpdateQueue queue, @Nullable Path jar) {
        String name = jar == null ? "" : String.valueOf(jar.getFileName());
        return name.endsWith(DISABLED) != queue.getInUse(false).contains(name);
    }

    private static String nameIn(Path mods, Path jar) {
        return String.valueOf(mods.toAbsolutePath().normalize().relativize(jar.toAbsolutePath().normalize()))
                .replace('\\', '/');
    }

    private static boolean isAppProfile(Path mods) {
        Path profile = mods.toAbsolutePath().normalize().getParent();
        Path profiles = profile == null ? null : profile.getParent();
        return profiles != null && profiles.endsWith("profiles");
    }

    private static String findChange(UpdateQueue queue, UpdateQueue.Entry entry, Path mods) throws IOException {
        Path staged = Path.of(entry.stagedJar());
        Path running = findRunning(entry, mods);
        if (!Files.exists(staged)) {
            return "the new jar is no longer at " + staged;
        }
        if (!FileHashes.findSha256(staged).equals(entry.stagedSha256())) {
            return "the new jar changed after it was queued";
        }
        if (running != null && !FileHashes.findSha256(running).equals(entry.runningSha256())) {
            return "the running jar changed after the update was queued";
        }

        Path into = findTarget(queue, staged, running, mods);
        if (Files.isRegularFile(into) && (running == null || !Files.isSameFile(into, running))
                && !FileHashes.findSha256(into).equals(entry.stagedSha256())) {
            return "another jar named " + into.getFileName() + " is in the mods folder";
        }
        return "";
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

    record PlacedJar(Path into, @Nullable Path aside, List<Move> moves) {
    }

    private static Path findSwap(Path staged) {
        return staged.resolveSibling(staged.getFileName() + ".swap");
    }

    static void finishCut(UpdateQueue queue, Path mods, Path replaced) throws IOException {
        if ((queue.getEntries().isEmpty() && queue.getReverts().isEmpty()) || !Files.isDirectory(mods)) {
            return;
        }
        try (Alone alone = Alone.wait(replaced, START_WAIT)) {
            if (!alone.isHeld()) {
                throw new AccessDeniedException(replaced.toString(), null, "the last game's updates still go in");
            }
            List<UpdateQueue.Entry> read = queue.getEntries();
            putBackSteppedOut(mods);
            Map<String, PlacedJar> placed = new LinkedHashMap<>();
            for (UpdateQueue.Entry entry : read) {
                PlacedJar in = findPlaced(entry, mods, replaced);
                Path staged = Path.of(entry.stagedJar());
                if (in != null) {
                    placed.put(entry.modId(), in);
                } else if (Files.exists(findSwap(staged))) {
                    Disk.move(findSwap(staged), staged);
                }
            }
            writeQueue(queue, read, read, Map.of(), placed, mods, replaced);
        }
    }

    private static void putBackSteppedOut(Path mods) throws IOException {
        try (Stream<Path> below = Files.walk(mods, 6)) {
            for (Path out : below.filter(file -> file.toString().endsWith(STEPPED_OUT)).toList()) {
                String name = String.valueOf(out.getFileName());
                Path jar = out.resolveSibling(name.substring(0, name.length() - STEPPED_OUT.length()));
                if (Files.exists(jar)) {
                    deleteIfFree(out);
                } else {
                    Disk.rename(out, jar);
                }
            }
        }
    }

    private static @Nullable PlacedJar findPlaced(UpdateQueue.Entry entry, Path mods, Path replaced)
            throws IOException {
        Path staged = Path.of(entry.stagedJar());
        boolean added = entry.runningJar().isEmpty();
        Path old = added ? staged : Path.of(entry.runningJar());
        Path aside = added ? null : replaced.resolve(stripDisabled(old.getFileName()));
        if (aside == null ? Files.exists(staged) : !isJar(aside, entry.runningSha256())) {
            return null;
        }

        Path running = findRunning(entry, mods);
        if (running != null && isJar(running, entry.runningSha256())) {
            return null;
        }
        Path there = !added && old.normalize().startsWith(mods.toAbsolutePath().normalize()) ? old
                : mods.resolve(String.valueOf(old.getFileName()));
        for (String name : List.of(stripDisabled(old.getFileName()), String.valueOf(staged.getFileName()))) {
            for (Path in : List.of(there.resolveSibling(name), there.resolveSibling(name + DISABLED))) {
                if (isJar(in, entry.stagedSha256())) {
                    return new PlacedJar(in, aside, List.of());
                }
            }
        }
        return null;
    }

    private static boolean isJar(Path file, String sha256) throws IOException {
        return Files.isRegularFile(file) && FileHashes.findSha256(file).equals(sha256);
    }

    private record Alone(@Nullable FileChannel file, boolean isHeld) implements AutoCloseable {
        static Alone wait(Path replaced, Duration most) {
            Instant until = Instant.now().plus(most);
            FileChannel file = null;
            try {
                Files.createDirectories(replaced);
                file = FileChannel.open(replaced.resolveSibling("swapping.lock"), StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE);
                while (file.tryLock() == null) {
                    if (Instant.now().isAfter(until)) {
                        return new Alone(file, false);
                    }
                    LockSupport.parkNanos(100_000_000L);
                }
            } catch (IOException noLocks) {
                print("no lock beside " + replaced + ": " + noLocks);
            }
            return new Alone(file, true);
        }

        @Override
        public void close() throws IOException {
            if (this.file != null) {
                this.file.close();
            }
        }
    }

    private static PlacedJar moveOne(UpdateQueue queue, UpdateQueue.Entry entry, Path mods, Path replaced,
            List<Move> moves) throws IOException {
        Path staged = Path.of(entry.stagedJar());
        Path running = findRunning(entry, mods);
        Path into = findTarget(queue, staged, running, mods);
        Files.createDirectories(replaced);
        if (running == null) {
            move(staged, into, moves);
            return new PlacedJar(into, null, moves);
        }
        Path aside = replaced.resolve(stripDisabled(running.getFileName()));

        Path swap = findSwap(staged);
        move(staged, swap, moves);
        exchange(swap, running, into, aside, moves);
        return new PlacedJar(into, aside, moves);
    }

    private static void exchange(Path next, Path running, Path into, Path aside, List<Move> moved) throws IOException {
        moveOver(next, running, aside, moved);

        boolean same = into.equals(running) || (Files.exists(into) && Files.isSameFile(running, into)
                && String.valueOf(into.getFileName()).equalsIgnoreCase(String.valueOf(running.getFileName())));
        if (!same) {
            move(running, into, moved);
        }
    }

    private static void moveOver(Path next, Path running, Path aside, List<Move> moved) throws IOException {
        Disk.link(running, aside);
        try {
            try {
                putOver(next, running);
            } catch (IOException refused) {
                print(running + " is not replaced at once: " + refused);
                stepOver(next, running);
            }
        } catch (IOException e) {
            deleteIfFree(aside);
            throw e;
        }
        moved.add(new Move(next, running, false, aside));
    }

    private static void stepOver(Path next, Path running) throws IOException {
        Path out = running.resolveSibling(running.getFileName() + STEPPED_OUT);
        if (!running.toFile().setWritable(true)) {
            print(running + " stays read-only");
        }
        Disk.rename(running, out);
        try {
            Disk.move(next, running);
        } catch (IOException e) {
            goBack(new Move(running, out, false, null));
            throw e;
        }
        deleteIfFree(out);
    }

    private static void putOver(Path from, Path to) throws IOException {
        try {
            Disk.replace(from, to);
        } catch (AtomicMoveNotSupportedException otherDisk) {
            Disk.copy(from, to);
            deleteIfFree(from);
        }
    }

    private static void deleteIfFree(Path jar) {
        try {
            Disk.delete(jar);
        } catch (IOException held) {
            print(jar + " could not be deleted: " + held);
        }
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
                Path out = removedJars.resolve(on.getFileName());
                if (aside != null) {
                    makeRoom(now, out, moved);
                    boolean wasOff = now.equals(off);
                    exchange(aside, now, on.resolveSibling(one.aside() + (wasOff ? DISABLED : "")), out, moved);
                    records.removeIf(record -> record.file().equals(one.aside()));
                    print(one.name() + " " + one.toVersion() + " is taken back out, " + one.fromVersion() + " is back");
                } else {
                    setAside(now, out, moved);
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

    static List<String> moveInUse(UpdateQueue queue, Path given, Path replaced) throws IOException {
        Path mods = given.toAbsolutePath().normalize();
        List<String> failed = new ArrayList<>();
        for (boolean removal : new boolean[] {false, true}) {
            for (String file : queue.getInUse(removal)) {
                Path jar = mods.resolve(file).normalize();
                try {
                    if (removal && isStillToReplace(queue, jar)) {
                        failed.add(file + " could not be moved: the version that takes its place is still to go in");
                        continue;
                    }
                    if (!mods.equals(jar.getParent())) {
                        print(file + " is not a jar of the mods folder; left");
                    } else if (Files.exists(jar) && removal && isPlaced(queue, mods, jar)) {
                        print(file + " was put in at this close; it stays");
                    } else if (Files.exists(jar) && removal) {
                        Path out = findRemovedJars(replaced);
                        Files.createDirectories(out);
                        setAside(jar, out.resolve(file), new ArrayList<>());
                        print(file + " left the mods folder for " + out);
                    } else if (Files.exists(jar)) {
                        String name = stripDisabled(jar.getFileName());
                        Path other = mods.resolve(name.equals(file) ? file + DISABLED : name);
                        if (!Files.exists(other)) {
                            Disk.rename(jar, other);
                            print(file + " is " + other.getFileName() + " now, as the player left the mod");
                        }
                    }
                    queue.dropInUse(file);
                } catch (IOException e) {
                    failed.add(file + " could not be moved: " + e);
                }
            }
        }
        return failed;
    }

    private static boolean isStillToReplace(UpdateQueue queue, Path jar) {
        return queue.getEntries().stream().anyMatch(entry -> !entry.runningJar().isEmpty()
                && stripDisabled(Path.of(entry.runningJar()).getFileName()).equals(String.valueOf(jar.getFileName())));
    }

    private static void setAside(Path from, Path to, List<Move> moved) throws IOException {
        makeRoom(from, to, moved);
        move(from, to, moved);
    }

    private static void makeRoom(Path from, Path to, List<Move> moved) throws IOException {
        if (Files.exists(to) && !Files.isSameFile(from, to)) {
            int number = 1;
            Path older = to.resolveSibling(to.getFileName() + "." + number);
            while (Files.exists(older)) {
                older = to.resolveSibling(to.getFileName() + "." + ++number);
            }
            move(to, older, moved);
        }
    }

    private static void move(Path from, Path to, List<Move> moved) throws IOException {
        boolean linked = Files.exists(to) && Files.isSameFile(from, to);
        if (linked) {
            Disk.delete(from);
        } else {
            Disk.move(from, to);
        }
        moved.add(new Move(from, to, linked, null));
    }

    private static void putBack(List<Move> moved) {
        moved.reversed().forEach(JarSwapper::goBack);
    }

    static boolean takeOut(PlacedJar in) {
        for (int at = in.moves().size() - 1; at >= 0; at--) {
            if (!goBack(in.moves().get(at))) {
                try {
                    for (Move move : in.moves().subList(at + 1, in.moves().size())) {
                        if (move.aside() != null) {
                            moveOver(move.from(), move.to(), move.aside(), new ArrayList<>());
                        } else {
                            move(move.from(), move.to(), new ArrayList<>());
                        }
                    }
                } catch (IOException e) {
                    print(in.into() + " could not be put in again: " + e);
                }
                return false;
            }
        }
        return true;
    }

    private static boolean goBack(Move move) {
        for (int tries = 1;; tries++) {
            try {
                if (move.aside() != null) {
                    moveOver(move.aside(), move.to(), move.from(), new ArrayList<>());
                } else if (Files.exists(move.from())) {
                    throw new FileAlreadyExistsException(move.from().toString());
                } else if (move.linked()) {
                    Disk.copy(move.to(), move.from());
                } else {
                    Disk.move(move.to(), move.from());
                }
                return true;
            } catch (IOException e) {
                if (tries == BACK_TRIES || e instanceof FileAlreadyExistsException || !Files.exists(move.to())) {
                    print(move.to() + " could not go back to " + move.from() + ": " + e);
                    return false;
                }
                LockSupport.parkNanos(250_000_000L);
            }
        }
    }
}
