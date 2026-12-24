package dev.moon.hotwire.update;

import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.config.JsonFile;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

public final class UpdateQueue {
    static final int VERSION = 1;

    public record Entry(String modId, String name, String fromVersion, String toVersion, String runningJar,
            String runningSha256, String stagedJar, String stagedSha256, String reason, long queuedAtMillis) {
        Entry withReason(String why) {
            return new Entry(this.modId, this.name, this.fromVersion, this.toVersion, this.runningJar,
                    this.runningSha256, this.stagedJar, this.stagedSha256, why, this.queuedAtMillis);
        }
    }

    public static String placeOf(Path jar) {
        return String.valueOf(jar.toAbsolutePath().normalize());
    }

    record ReplacedJar(String modId, String name, String version, String file) {
    }

    public record AppliedJar(String modId, String name, String fromVersion, String toVersion, String file,
            String sha256, String aside, long atMillis, String mods) {
        public boolean isIn(Path folder) {
            try {
                return this.mods != null && Path.of(this.mods).equals(folder.toAbsolutePath().normalize());
            } catch (InvalidPathException e) {
                return false;
            }
        }
    }

    private static final class QueueFile {
        @SuppressWarnings("UnusedVariable")
        final int version = VERSION;
        List<Entry> entries = new ArrayList<>();
        List<ReplacedJar> replaced = new ArrayList<>();
        List<AppliedJar> applied = new ArrayList<>();
        List<AppliedJar> reverts = new ArrayList<>();

        Entry over(Entry entry) {
            if (!entry.runningJar().isEmpty()) {
                return entry;
            }
            for (AppliedJar one : this.applied) {
                if (one.modId().equals(entry.modId()) && one.mods() != null) {
                    Path there = Path.of(one.mods()).resolve(one.file());
                    try {
                        if (Files.isRegularFile(there) && FileHashes.findSha256(there).equals(one.sha256())) {
                            return new Entry(entry.modId(), entry.name(), one.toVersion(), entry.toVersion(),
                                    placeOf(there), one.sha256(), entry.stagedJar(), entry.stagedSha256(),
                                    entry.reason(), entry.queuedAtMillis());
                        }
                    } catch (IOException e) {
                    }
                }
            }
            return entry;
        }

        List<String> offs = new ArrayList<>();
        List<String> removals = new ArrayList<>();

        List<String> ranNew = new ArrayList<>();
    }

    private final JsonFile<QueueFile> file;
    private Runnable onAdded = () -> { };

    private final Set<String> placedEarly = ConcurrentHashMap.newKeySet();

    public UpdateQueue(Path path) {
        this.file = new JsonFile<>(path, QueueFile.class, QueueFile::new);
    }

    private QueueFile load() {
        QueueFile queued = this.file.load();
        queued.entries = queued.entries == null ? new ArrayList<>() : queued.entries;
        queued.replaced = queued.replaced == null ? new ArrayList<>() : queued.replaced;
        queued.entries.removeIf(entry -> entry == null || entry.modId() == null || entry.reason() == null);
        queued.replaced.removeIf(record -> record == null || record.file() == null);
        queued.applied = queued.applied == null ? new ArrayList<>() : queued.applied;
        queued.reverts = queued.reverts == null ? new ArrayList<>() : queued.reverts;
        queued.offs = queued.offs == null ? new ArrayList<>() : queued.offs;
        queued.removals = queued.removals == null ? new ArrayList<>() : queued.removals;
        queued.ranNew = queued.ranNew == null ? new ArrayList<>() : queued.ranNew;
        queued.applied.removeIf(UpdateQueue::isBroken);
        queued.reverts.removeIf(UpdateQueue::isBroken);
        return queued;
    }

    private static boolean isBroken(@Nullable AppliedJar applied) {
        return applied == null || applied.modId() == null || applied.file() == null || applied.sha256() == null
                || applied.aside() == null;
    }

    public void markPlacedEarly(String modId) {
        this.placedEarly.add(modId);
    }

    public boolean isPlacedEarly(String modId) {
        return this.placedEarly.contains(modId);
    }

    public synchronized void setOnAdded(Runnable onAdded) {
        this.onAdded = onAdded;
    }

    public synchronized List<Entry> getEntries() {
        return List.copyOf(this.load().entries);
    }

    public static Path putInStaging(Path staging, Path jar, boolean linked) throws IOException {
        Files.createDirectories(staging);
        Path named = staging.resolve(String.valueOf(jar.getFileName()));
        if (named.toAbsolutePath().normalize().equals(jar.toAbsolutePath().normalize())) {
            return named;
        }

        ModManifest there = Files.isRegularFile(named) ? JarLookup.findManifest(named) : null;
        ModManifest coming = there == null ? null : JarLookup.findManifest(jar);
        Path staged = there != null && coming != null && !there.id().equals(coming.id())
                ? Files.createDirectories(staging.resolve(coming.id())).resolve(String.valueOf(jar.getFileName()))
                : named;
        Path part = staged.resolveSibling(staged.getFileName() + ".part");
        Files.deleteIfExists(part);
        try {
            if (linked) {
                Files.createLink(part, jar);
            } else {
                Files.copy(jar, part, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | UnsupportedOperationException e) {
            if (!linked) {
                throw e;
            }
            Files.copy(jar, part, StandardCopyOption.REPLACE_EXISTING);
        }
        AtomicFiles.moveInto(part, staged);
        return staged;
    }

    public void add(Entry entry) throws IOException {
        synchronized (this) {
            QueueFile queued = this.load();
            queued.entries.removeIf(other -> other.modId().equals(entry.modId()));
            queued.entries.add(queued.over(entry));
            this.file.save(queued);
        }
        this.onAdded.run();
    }

    public void addInUse(String file, boolean removal) throws IOException {
        synchronized (this) {
            QueueFile queued = this.load();
            queued.offs.remove(file);
            queued.removals.remove(file);
            (removal ? queued.removals : queued.offs).add(file);
            this.file.save(queued);
        }
        this.onAdded.run();
    }

    public synchronized void dropInUse(@Nullable String file) throws IOException {
        QueueFile queued = this.load();
        int before = queued.offs.size() + queued.removals.size();
        if (file == null) {
            queued.offs.clear();
            queued.removals.clear();
        } else {
            queued.offs.remove(file);
            queued.removals.remove(file);
        }
        if (queued.offs.size() + queued.removals.size() != before) {
            this.file.save(queued);
        }
    }

    public synchronized List<String> getInUse(boolean removals) {
        QueueFile queued = this.load();
        return List.copyOf(removals ? queued.removals : queued.offs);
    }

    public synchronized void markRanNew(String modId) throws IOException {
        QueueFile queued = this.load();
        queued.ranNew.removeIf(id -> id.equals(modId)
                || queued.entries.stream().noneMatch(entry -> entry.modId().equals(id)));
        queued.ranNew.add(modId);
        this.file.save(queued);
    }

    public synchronized Set<String> getRanNew() {
        QueueFile queued = this.load();
        Set<String> ran = new HashSet<>(queued.ranNew);
        ran.removeIf(id -> queued.entries.stream().noneMatch(entry -> entry.modId().equals(id)));
        return ran;
    }

    public synchronized void remove(String modId) throws IOException {
        QueueFile queued = this.load();
        queued.entries.removeIf(entry -> entry.modId().equals(modId));
        this.file.save(queued);
    }

    synchronized void replace(List<Entry> read, List<Entry> entries) throws IOException {
        QueueFile queued = this.load();
        queued.entries = keepQueuedSince(queued.entries, read, entries);
        this.file.save(queued);
    }

    synchronized void replaceAll(List<Entry> read, List<Entry> entries, List<ReplacedJar> records,
            List<AppliedJar> placed) throws IOException {
        QueueFile queued = this.load();
        queued.entries = keepQueuedSince(queued.entries, read, entries);
        queued.replaced = new ArrayList<>(records);
        for (AppliedJar one : placed) {
            queued.applied.removeIf(other -> other.modId().equals(one.modId()));
            queued.applied.add(one);
        }
        this.file.save(queued);
    }

    private static List<Entry> keepQueuedSince(List<Entry> now, List<Entry> read, List<Entry> entries) {
        List<Entry> all = new ArrayList<>(entries);
        for (Entry one : now) {
            if (read.stream().noneMatch(seen -> seen.modId().equals(one.modId())
                    && seen.stagedSha256().equals(one.stagedSha256()))) {
                all.add(one);
            }
        }
        return all;
    }

    public synchronized void addApplied(AppliedJar placed) throws IOException {
        QueueFile queued = this.load();
        queued.applied.removeIf(other -> other.modId().equals(placed.modId()));
        queued.applied.add(placed);
        this.file.save(queued);
    }

    public synchronized void dropApplied(String modId) throws IOException {
        QueueFile queued = this.load();
        if (queued.applied.removeIf(other -> other.modId().equals(modId))) {
            this.file.save(queued);
        }
    }

    public synchronized List<AppliedJar> getApplied() {
        return List.copyOf(this.load().applied);
    }

    public boolean isUnread() {
        return this.file.isUnread();
    }

    public synchronized void confirmApplied() throws IOException {
        QueueFile queued = this.load();
        if (queued.applied.isEmpty() && queued.reverts.isEmpty()) {
            return;
        }
        queued.applied.clear();
        queued.reverts.clear();
        this.file.save(queued);
    }

    public synchronized void queueReverts(List<AppliedJar> back) throws IOException {
        QueueFile queued = this.load();
        for (AppliedJar one : back) {
            queued.reverts.removeIf(other -> other.modId().equals(one.modId()));
            queued.reverts.add(one);
        }
        this.file.save(queued);
    }

    public synchronized List<AppliedJar> getReverts() {
        return List.copyOf(this.load().reverts);
    }

    synchronized void finishReverts(List<AppliedJar> done, List<ReplacedJar> records) throws IOException {
        QueueFile queued = this.load();
        for (AppliedJar one : done) {
            queued.reverts.removeIf(other -> other.modId().equals(one.modId()));
            queued.applied.removeIf(other -> other.modId().equals(one.modId()));
        }
        queued.replaced = new ArrayList<>(records);
        this.file.save(queued);
    }

    synchronized List<ReplacedJar> getReplaced() {
        return List.copyOf(this.load().replaced);
    }

    synchronized void addReplaced(ReplacedJar record) throws IOException {
        QueueFile queued = this.load();
        queued.replaced.removeIf(other -> other.file().equals(record.file()));
        queued.replaced.add(record);
        this.file.save(queued);
    }

    synchronized void replaceReplaced(List<ReplacedJar> records) throws IOException {
        QueueFile queued = this.load();
        queued.replaced = new ArrayList<>(records);
        this.file.save(queued);
    }
}
