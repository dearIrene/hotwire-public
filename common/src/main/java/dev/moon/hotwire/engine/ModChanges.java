package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.AddSupport;
import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.concurrent.Tasks;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModJarException;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.AddPreview;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.update.ModUpdater;
import dev.moon.hotwire.update.OwnedFiles;
import dev.moon.hotwire.update.UpdateMethod;
import dev.moon.hotwire.update.UpdatePlan;
import dev.moon.hotwire.update.UpdatePreview;
import dev.moon.hotwire.update.UpdateSupport;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModChanges {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModChanges.class);

    private static final Duration SAVE_WAIT = Duration.ofMinutes(10);

    private final @Nullable JvmParts parts;
    private final String refusal;
    private final InstalledMods installed;
    private final Tasks tasks;

    private final NextStartQueue later;

    private final Map<Path, List<Path>> comingWith = new ConcurrentHashMap<>();

    private final Set<String> triedForRestart = ConcurrentHashMap.newKeySet();

    public ModChanges(@Nullable JvmParts parts, String refusal, InstalledMods installed, Tasks tasks,
            NextStartQueue later) {
        this.parts = parts;
        this.refusal = refusal;
        this.installed = installed;
        this.tasks = tasks;
        this.later = later;
    }

    public ModAdder.Result addNow(Path jar) {
        JvmParts ready = this.parts;
        if (ready == null) {
            return new ModAdder.Result.Refused(this.refusal);
        }
        ModAdder.Result back = ready.adds().restoreDeleted(jar, ids -> ready.runner().turnOn(ids).result());
        List<Path> with = this.comingWith.getOrDefault(jar, List.of());
        ModAdder.Result result = back != null ? back : with.isEmpty() ? ready.adds().add(jar, this.installed::nameOf)
                : ready.adds().addTogether(this.withComing(jar, with), this.installed::nameOf);
        ModManifest manifest = JarLookup.findManifest(jar);
        if (manifest != null && ModAdder.isRestartOnly(result)
                && isOwnRefusal(result, manifest.id(), this.installed::isInstalled)) {
            this.triedForRestart.add(manifest.id() + "@" + manifest.version());
        }
        return result;
    }

    static boolean isOwnRefusal(ModAdder.Result result, String id, Predicate<String> installed) {
        if (!(result instanceof ModAdder.Result.Failed failed && failed.cause() instanceof RebuildException refused)) {
            return true;
        }
        Set<String> blamed = refused.findBlamedMods();
        return !blamed.isEmpty() && blamed.stream().allMatch(mod -> mod.equals(id) || !installed.test(mod));
    }

    private @Nullable AddPreview findTriedPreview(Path jar) {
        ModManifest manifest = JarLookup.findManifest(jar);
        return manifest == null || !this.triedForRestart.contains(manifest.id() + "@" + manifest.version()) ? null
                : AddPreview.ofLater(manifest.name(), manifest.version(), List.of(Lang.get("hotwire.add.later.tried")));
    }

    public void addWith(Path jar, List<Path> with) {
        this.comingWith.put(jar, List.copyOf(with));
    }

    List<Path> findJarsOf(Path jar) {
        return this.withComing(jar, this.comingWith.getOrDefault(jar, List.of()));
    }

    private List<Path> withComing(Path jar, List<Path> with) {
        List<Path> all = new ArrayList<>(with);
        all.add(jar);
        return all;
    }

    public ModAdder.@Nullable Result addTogetherNow(List<Path> jars) {
        JvmParts ready = this.parts;
        if (ready == null) {
            return null;
        }
        for (Path jar : jars) {
            ModManifest manifest = JarLookup.findManifest(jar);
            if (manifest == null || ready.adds().isDeleted(manifest.id())) {
                return null;
            }
        }
        return ready.adds().addTogether(jars, this.installed::nameOf);
    }

    public ModAdder.Result addWithReopen(Path jar, boolean byPlayer) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.REOPEN_ADD,
                String.valueOf(jar.getFileName()));
        ModManifest named = JarLookup.findManifest(jar);
        Telemetry.nameMods(journal, named == null ? List.of() : List.of(named.id()));
        ModAdder.Result result;
        try {
            JvmParts ready = this.parts;
            result = ready == null ? this.addNow(jar) : this.findTriedPreview(jar) != null
                    ? new ModAdder.Result.Refused(Lang.get("hotwire.add.later.tried"), true)
                    : ready.adds().addAroundReopen(() -> this.addNow(jar), byPlayer, this.findJarsOf(jar));
        } catch (RuntimeException e) {
            journal.endThrown();
            throw e;
        }
        AddSupport.endJournal(journal, result);
        return result;
    }

    public boolean isInstalledJar(Path jar) {
        JvmParts ready = this.parts;
        return ready != null && ready.adds().isInstalledJar(jar);
    }

    public Map<String, String> checkQueue() {
        JvmParts ready = this.parts;
        return ready == null ? Map.of() : ready.updates().checkQueue();
    }

    public ModAdder.Result queueAddAlone(Path jar) {
        ModManifest owned = JarLookup.findManifest(jar);
        if (owned != null && OwnedFiles.isOwned(owned.id())) {
            return new ModAdder.Result.Queued(owned.id(), Lang.get("hotwire.api.owned_next_start", owned.name()));
        }
        ModAdder.Result queued = this.queueAdd(jar);
        String why = queued instanceof ModAdder.Result.Queued one ? this.checkQueue().get(one.id()) : null;
        return why == null ? queued : new ModAdder.Result.Refused(why);
    }

    public ModAdder.Result queueAdd(Path jar) {
        for (Path with : this.comingWith.getOrDefault(jar, List.of())) {
            ModAdder.Result queued = this.queueAdd(with);
            if (!(queued instanceof ModAdder.Result.Queued)) {
                return queued;
            }
        }
        JvmParts ready = this.parts;
        if (ready == null) {
            return this.later.queue(jar);
        }
        if (!ready.adds().isInstalledJar(jar)) {
            return ready.adds().queue(jar);
        }
        ModUpdater.Result update = ready.updates().queueForNextStart(jar);
        return switch (update) {
            case ModUpdater.Result.Queued queued -> new ModAdder.Result.Queued(queued.id(),
                    UpdateSupport.describe(update));
            case ModUpdater.Result.Updated updated -> new ModAdder.Result.Queued(updated.id(),
                    UpdateSupport.describe(update));
            case ModUpdater.Result.Refused refused -> new ModAdder.Result.Refused(refused.reason());
            case ModUpdater.Result.Failed failed -> new ModAdder.Result.Failed(failed.reason(), failed.cause());
        };
    }

    public boolean setsUpOnJoin(Path jar) {
        JvmParts ready = this.parts;
        return ready != null && this.findJarsOf(jar).stream().anyMatch(ready.adds()::setsUpOnJoin);
    }

    public String copyIntoMods(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? "" : ready.adds().copyIntoMods(this.findJarsOf(jar));
    }

    public ModUpdater.Result updateNow(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? new ModUpdater.Result.Refused(this.refusal) : ready.updates().updateNow(jar);
    }

    public List<ModUpdater.Result> updateAllNow(List<Path> jars) {
        JvmParts ready = this.parts;
        if (ready == null) {
            return jars.stream().<ModUpdater.Result>map(jar -> new ModUpdater.Result.Refused(this.refusal)).toList();
        }
        return ready.updates().updateAll(jars);
    }

    public ModUpdater.Result queueUpdate(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? new ModUpdater.Result.Refused(this.refusal) : ready.updates().queueForNextStart(jar);
    }

    public boolean isUpdatedInPlace(ModUpdater.SortResult.Planned planned) {
        JvmParts ready = this.parts;
        return ready != null && ready.updates().getUpdater().findMethodNow(planned) == UpdateMethod.IN_PLACE;
    }

    public List<ModUpdater.SortResult> previewUpdates(List<Path> jars) {
        JvmParts ready = this.parts;
        return ready == null ? List.of() : ready.updates().getUpdater().previewAll(jars);
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public void updateAfterWorld(@Nullable Thread saving) {
        JvmParts ready = this.parts;
        if (ready != null) {
            this.tasks.submit("update after the world", () -> {
                if (!ready.updates().getUpdater().hasAfterWorld()) {
                    return true;
                }
                if (saving != null && !hasEnded(saving)) {
                    LOGGER.warn("[Hotwire] the world's server still saves after {} s, so the updates that waited for"
                            + " the world wait on", SAVE_WAIT.toSeconds());
                    return false;
                }
                ready.updates().updateAfterWorld();
                return true;
            });
        }
    }

    CompletableFuture<Boolean> awaitSave(@Nullable Thread saving) {
        return this.tasks.submit("wait for the world's save", () -> saving == null || hasEnded(saving));
    }

    private static boolean hasEnded(Thread thread) {
        try {
            thread.join(SAVE_WAIT.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !thread.isAlive();
    }

    public void describePlans(Path jar, Consumer<String> out) throws ModJarException {
        JvmParts ready = this.parts;
        if (ready != null) {
            ready.updates().getUpdater().describePlans(jar, out);
        }
    }

    CompletableFuture<Boolean> planAhead(Path jar) {
        return this.tasks.submit("plan ahead", () -> this.planUpdate(jar) != null);
    }

    CompletableFuture<List<ModUpdater.Result>> queueAll(List<Path> jars) {
        return this.tasks.submit("queue updates", () -> {
            JvmParts ready = this.parts;
            return ready == null ? jars.stream().map(this::queueUpdate).toList()
                    : ready.updates().queueAllForNextStart(jars);
        });
    }

    CompletableFuture<List<ModUpdater.Result>> updateAll(List<Path> jars) {
        return this.tasks.submit("update all", () -> this.updateAllNow(jars));
    }

    public @Nullable UpdatePlan planUpdate(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? null : ready.updates().getUpdater().findPlan(jar);
    }

    public List<Path> findCarriedToAdd(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? List.of() : ready.updates().getUpdater().findCarriedToAdd(jar);
    }

    public UpdatePreview previewUpdate(Path jar) {
        JvmParts ready = this.parts;
        return ready == null ? this.later.previewUpdate(jar) : ready.updates().getUpdater().preview(jar);
    }

    public CompletableFuture<AddPreview> dryRunAdd(Path jar) {
        return this.dryRunAdd(jar, this.comingWith.getOrDefault(jar, List.of()));
    }

    public CompletableFuture<AddPreview> dryRunAdd(Path jar, List<Path> with) {
        JvmParts ready = this.parts;
        if (ready == null) {
            return CompletableFuture.completedFuture(this.later.previewAdd(jar));
        }
        AddPreview tried = this.findTriedPreview(jar);
        if (tried != null) {
            return CompletableFuture.completedFuture(tried);
        }
        long asked = System.nanoTime();
        return this.tasks.submit("dry-run add", () -> {
            LOGGER.info("[Hotwire] the dry run of {} waited {} ms for the worker", jar.getFileName(),
                    (System.nanoTime() - asked) / 1_000_000);
            return ready.adds().preview(jar, with);
        });
    }

    public CompletableFuture<UpdatePreview> dryRunUpdate(Path jar) {
        JvmParts ready = this.parts;
        if (ready == null) {
            return CompletableFuture.completedFuture(this.later.previewUpdate(jar));
        }
        return this.tasks.submit("dry-run update", () -> ready.updates().getUpdater().preview(jar));
    }

    public boolean canUpdate(Path jar) {
        JvmParts ready = this.parts;
        return ready != null && ready.updates().canUpdate(jar);
    }
}
