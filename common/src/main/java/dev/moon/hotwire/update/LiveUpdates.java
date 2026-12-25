package dev.moon.hotwire.update;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.add.OpenOneConfig;
import dev.moon.hotwire.engine.LifecycleListeners;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.ModJarException;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jar.ZipBytes;
import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.mixin_copy.ConfigTrim;
import dev.moon.hotwire.redefine.ConstructedFields;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.RebuildException;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.ModMixins;
import dev.moon.hotwire.switching.Progress;
import dev.moon.hotwire.switching.SwitchApplier;
import dev.moon.hotwire.switching.SwitchTimes;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.update.UpdatePlan.ClassAction;
import dev.moon.hotwire.update.UpdatePlan.UpdateNotice;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LiveUpdates implements ModUpdater.Live {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveUpdates.class);

    private record Ready(ModUpdater.SortResult.Planned planned, Map<String, byte[]> entries, Map<String,
            byte[]> changed,
            List<String> ids, List<Runnable> opening, Map<String, Map<String, byte[]>> carriedEntries) {
        ModManifest manifest() {
            return this.planned.manifest();
        }

        UpdatePlan plan() {
            return this.planned.whole().plan();
        }
    }

    private final ModUpdater.Engine engine;
    private final ModUpdater.Stay stay;

    private final Set<String> registered = new HashSet<>();

    private final UpdateGame game;

    private final Map<String, Set<String>> waiting;

    public LiveUpdates(ModUpdater.Engine engine, ModUpdater.Stay stay, UpdateGame game,
            Map<String, Set<String>> waiting) {
        this.game = game;
        this.engine = engine;
        this.stay = stay;
        this.waiting = waiting;
    }

    @Override
    public List<ModUpdater.Result> apply(List<ModUpdater.SortResult.Planned> updates) {
        ModUpdater.Result[] results = new ModUpdater.Result[updates.size()];
        List<Ready> ready = new ArrayList<>();
        List<Integer> at = new ArrayList<>();
        for (int i = 0; i < updates.size(); i++) {
            ModUpdater.SortResult.Planned planned = updates.get(i);
            try {
                Ready one = this.read(planned);
                Optional<String> notAdded = this.addCarried(planned);
                if (notAdded.isPresent()) {
                    results[i] = new ModUpdater.Result.Failed(notAdded.get(),
                            new IllegalStateException(notAdded.get()));
                } else {
                    ready.add(one);
                    at.add(i);
                }
            } catch (ModJarException e) {
                results[i] = new ModUpdater.Result.Refused(Lang.get("hotwire.update.jar_unreadable",
                        planned.jar().getFileName(), e.getMessage()));
            }
        }
        SwitchTimes.mark("update: read jar");
        if (!ready.isEmpty()) {
            List<ModUpdater.Result> made = this.applyReady(ready);
            for (int i = 0; i < made.size(); i++) {
                results[at.get(i)] = made.get(i);
            }
        }
        return List.of(results);
    }

    private Optional<String> addCarried(ModUpdater.SortResult.Planned planned) {
        for (Path library : planned.whole().toAdd()) {
            ModManifest carried = JarLookup.findManifest(library);
            if (carried != null && this.engine.findVersionOf(carried.id()) != null) {
                continue;
            }
            Optional<String> refusal = this.engine.addCarried(library);
            if (refusal.isPresent()) {
                LOGGER.info("[Hotwire] {} carries {}, which could not be added: {}", planned.manifest().id(),
                        library.getFileName(), refusal.get());
                return Optional.of(Lang.get("hotwire.update.library_not_added", planned.manifest().name(),
                        library.getFileName(), refusal.get()));
            }
        }
        return Optional.empty();
    }

    private Ready read(ModUpdater.SortResult.Planned planned) throws ModJarException {
        UpdatePlan plan = planned.whole().plan();
        Map<String, byte[]> entries = readTaken(planned.jar(), planned.read(), plan, planned.whole().adoptsConfigs());
        Map<String, byte[]> changed = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>(List.of(planned.manifest().id()));
        collectChanged(entries, plan, changed);
        List<Runnable> opening = new ArrayList<>();
        this.collectOpening(plan, planned.read(), opening);
        Map<String, Map<String, byte[]>> carriedEntries = new HashMap<>();
        for (CarriedUpdates.Library carried : planned.whole().bundled()) {
            Map<String, byte[]> own = readTaken(carried.incoming(), carried.read(), carried.plan(),
                    carried.adoptsConfigs());
            collectChanged(own, carried.plan(), changed);
            ids.add(carried.manifest().id());
            carriedEntries.put(carried.manifest().id(), own);
            this.collectOpening(carried.plan(), carried.read(), opening);
        }
        return new Ready(planned, entries, changed, ids, opening, carriedEntries);
    }

    private static Map<String, byte[]> readTaken(Path jar, ModJar read, UpdatePlan plan, boolean adoptsConfigs)
            throws ModJarException {
        Set<String> wanted = new HashSet<>();
        plan.actions().forEach(action -> wanted.add(action.className() + ".class"));
        List<String> configs = adoptsConfigs ? ModMixins.of(read, ModPolicy.getSide()).configs() : List.of();
        wanted.addAll(configs);
        Map<String, byte[]> entries = UpdateDiffer.readEntries(jar, wanted::contains);
        Set<String> refmaps = new HashSet<>();
        for (String config : configs) {
            byte[] bytes = entries.get(config);
            try {
                String refmap = bytes == null ? null : ConfigTrim.readRefmapOf(bytes);
                if (refmap != null) {
                    refmaps.add(refmap);
                }
            } catch (RuntimeException broken) {
            }
        }
        if (!refmaps.isEmpty()) {
            entries.putAll(UpdateDiffer.readEntries(jar, refmaps::contains));
        }
        return entries;
    }

    private Set<String> findChained(List<String> lines) {
        Set<String> chained = new HashSet<>();
        Map<String, List<String>> callers = new HashMap<>();
        for (String line : lines) {
            int space = line.indexOf(' ');
            if (space < 0) {
                if (this.engine.getClasses().findLoaded(line.substring(0, line.indexOf("<init>"))) != null) {
                    chained.add(line);
                }
            } else {
                callers.computeIfAbsent(line.substring(space + 1), any -> new ArrayList<>())
                        .add(line.substring(0, space));
            }
        }
        Deque<String> next = new ArrayDeque<>(chained);
        while (!next.isEmpty()) {
            for (String caller : callers.getOrDefault(next.removeFirst(), List.of())) {
                if (chained.add(caller)) {
                    next.add(caller);
                }
            }
        }
        return chained;
    }

    private void collectOpening(UpdatePlan plan, ModJar read, List<Runnable> into) {
        for (UpdateNotice notice : plan.notices()) {
            if (notice instanceof UpdateNotice.WidenerOpens) {
                into.add(() -> this.engine.openWidener(read));
            } else if (notice instanceof UpdateNotice.AccessOpens access) {
                into.add(() -> this.engine.openAccess(access.lines(), read));
            } else if (notice instanceof UpdateNotice.ConstructorChains chains) {
                into.add(() -> {
                    Set<String> keys = this.findChained(chains.lines());
                    Linker.addAddedConstructors(keys);
                    this.registered.addAll(keys);
                });
            }
        }
    }

    private List<ModUpdater.Result> applyReady(List<Ready> ready) {
        List<SwitchApplier.Adoption> adoptions = new ArrayList<>();
        this.registered.clear();

        boolean replaced = false;
        try {
            this.engine.getApplier().getRebuilder().launchChanged();

            ready.forEach(one -> {
                one.planned().whole().bundled().forEach(carried ->
                        FabricLauncherBase.getLauncher().addToClassPath(carried.incoming()));
                FabricLauncherBase.getLauncher().addToClassPath(one.planned().jar());
            });
            this.engine.getApplier().getRebuilder().copy().markClassPathChanged();
            Map<String, byte[]> changed = new LinkedHashMap<>();
            List<String> ids = new ArrayList<>();
            Set<String> targets = new TreeSet<>();
            List<Set<String>> targetsOf = new ArrayList<>();
            for (Ready one : ready) {
                one.opening().forEach(Runnable::run);
                Set<String> own = new TreeSet<>();
                if (one.planned().whole().adoptsConfigs()) {
                    SwitchApplier.Adoption adoption = this.adopt(one.planned().read(), one.entries(), one.plan(),
                            one.changed());
                    adoptions.add(adoption);
                    own.addAll(adoption.targets());
                }
                for (CarriedUpdates.Library carried : one.planned().whole().bundled()) {
                    if (carried.adoptsConfigs()) {
                        SwitchApplier.Adoption adoption = this.adopt(carried.read(),
                                Objects.requireNonNull(one.carriedEntries().get(carried.manifest().id())),
                                        carried.plan(),
                                one.changed());
                        adoptions.add(adoption);
                        own.addAll(adoption.targets());
                    }
                }
                targetsOf.add(own);
                targets.addAll(own);
                changed.putAll(one.changed());
                ids.addAll(one.ids());
            }

            Runnable joined = () -> ready.forEach(one -> {
                for (CarriedUpdates.Library carried : one.planned().whole().bundled()) {
                    joinModList(carried.manifest().id(), carried.incoming());
                }
                joinModList(one.manifest().id(), one.planned().jar());
            });
            List<ListRefill> refills = this.findRefills(ready);

            ConstructedFields.startUpdating(changed.keySet());
            this.engine.getApplier().getRebuilder().startUpdating(ids);
            boolean ships = ready.stream().anyMatch(one -> ZipBytes.shipsAssets(one.planned().jar()));
            List<IntSupplier> late = ships ? InitHookRuns.beginWaitingLate() : List.of();
            Map<String, Path> paths = new LinkedHashMap<>();
            Map<String, Path> running = new LinkedHashMap<>();
            ready.forEach(one -> {
                paths.put(one.manifest().id(), one.planned().jar());
                running.put(one.manifest().id(), one.planned().running());
            });
            String updated = String.join(", ", paths.keySet());

            Runnable joinedWithAssets = () -> {
                joined.run();
                refills.forEach(refill -> runAfterReplace(updated, "a list its start made", refill::apply));
                try {
                    this.game.reloadForUpdated(paths, running, () -> {
                        int failed = late.stream().mapToInt(IntSupplier::getAsInt).sum();
                        if (failed > 0) {
                            LOGGER.warn("[Hotwire] {} of the late hooks of {} failed after its new assets loaded",
                                    failed, updated);
                        }
                    });
                } catch (RuntimeException | LinkageError e) {
                    LOGGER.warn("[Hotwire] the new assets of {} wait for the game's next reload", updated, e);
                }
            };
            SwitchApplier.ApplyResult applied;
            try {
                applied = this.engine.getApplier().replace(ids, changed, this.engine.on(), targets,
                        joinedWithAssets);
                replaced = true;
            } finally {
                ConstructedFields.endUpdating();
                this.engine.getApplier().getRebuilder().endUpdating();
                InitHookRuns.endWaitingLate();
            }
            SwitchTimes.mark("update: class path");
            Map<String, ModUpdater.NewJar> jars = new LinkedHashMap<>();
            ready.forEach(one -> jars.put(one.manifest().id(), new ModUpdater.NewJar(one.planned().jar(),
                    one.planned().read())));
            runAfterReplace(String.join(", ", jars.keySet()), "Hotwire's own list of mods",
                    () -> this.engine.onUpdated(jars));
            SwitchTimes.mark("update: learn");
            Progress shown = this.engine.getProgress();
            shown.stepUpdating(4);
            List<String> started = new ArrayList<>();
            for (int i = 0; i < ready.size(); i++) {
                shown.count(ready.get(i).manifest().name(), i, ready.size() * 2);
                started.add(this.start(ready.get(i)));
            }

            this.game.runLaunchSteps(ready.stream().flatMap(one -> one.ids().stream()).distinct().toList(),
                    this.engine.getClasses()::findLoaded);
            List<ModUpdater.Result> results = new ArrayList<>();
            for (int i = 0; i < ready.size(); i++) {
                Ready one = ready.get(i);
                shown.count(one.manifest().name(), ready.size() + i, ready.size() * 2);
                SwitchApplier.ApplyResult own = ready.size() == 1 ? applied : this.engine.getApplier()
                        .findShareOf(applied, one.ids(), one.changed(), targetsOf.get(i));
                results.add(this.finish(one, own, started.get(i)));
            }
            return results;
        } catch (RebuildException | RuntimeException | LinkageError e) {
            if (replaced) {
                if (e instanceof RuntimeException thrown) {
                    throw thrown;
                }
                if (e instanceof LinkageError thrown) {
                    throw thrown;
                }
                throw new IllegalStateException("the update threw once its classes were in", e);
            }

            adoptions.reversed().forEach(this.engine.getApplier()::revertAdoption);
            Linker.removeAddedConstructors(this.registered);
            List<ModUpdater.Result> failed = new ArrayList<>();
            for (Ready one : ready) {
                if (e instanceof RebuildException) {
                    LOGGER.info("[Hotwire] {} could not be updated in place: {}", one.manifest().id(), e.getMessage());
                } else {
                    LOGGER.warn("[Hotwire] {} could not be updated in place", one.manifest().id(), e);
                }
                failed.add(new ModUpdater.Result.Failed(Lang.get("hotwire.update.in_place_failed",
                        one.manifest().name(), e instanceof RebuildException ? e.getMessage() : e.toString()), e));
            }
            return failed;
        } finally {
            Games.getNow().getReloads().forgetPausedReload();
        }
    }

    private List<ListRefill> findRefills(List<Ready> ready) throws RebuildException {
        List<ListRefill> found = new ArrayList<>();
        for (Ready one : ready) {
            Map<String, UpdatePlan> plans = new LinkedHashMap<>(Map.of(one.manifest().id(), one.plan()));
            one.planned().whole().bundled().forEach(carried -> plans.put(carried.manifest().id(), carried.plan()));
            for (Map.Entry<String, UpdatePlan> plan : plans.entrySet()) {
                for (UpdateNotice notice : plan.getValue().notices()) {
                    if (notice instanceof UpdateNotice.ListsRefilled lists) {
                        Set<Class<?>> theirs = findClassesOf(plan.getKey());
                        for (String maker : lists.makers()) {
                            found.add(ListRefill.find(maker, this.engine.getClasses()::findLoaded, theirs));
                        }
                    }
                }
            }
        }
        return found;
    }

    private static Set<Class<?>> findClassesOf(String mod) {
        Instrumentation reader = JvmAccess.findCurrent();
        return reader == null ? Set.of() : Arrays.stream(LoadedClassList.of(reader)).filter(type -> !type.isHidden()
                && mod.equals(Owners.findModOf(type))).collect(Collectors.toSet());
    }

    private SwitchApplier.Adoption adopt(ModJar read, Map<String, byte[]> entries, UpdatePlan plan,
            Map<String, byte[]> changed) {
        for (ClassAction action : plan.actions()) {
            byte[] bytes = entries.get(action.className() + ".class");
            if (bytes != null && action.kind() == ClassAction.Kind.DEFINE) {
                changed.put(action.className(), bytes);
            }
        }
        ModMixins mixins = ModMixins.of(read, ModPolicy.getSide());
        Map<String, byte[]> configs = new LinkedHashMap<>();
        mixins.configs().forEach(config -> {
            byte[] bytes = entries.get(config);
            if (bytes != null) {
                configs.put(config, bytes);
            }
        });
        configs.putAll(SwitchApplier.findRefmaps(configs, entries));
        SwitchApplier.Adoption adoption = this.engine.getApplier().adoptUpdate(read.manifest().id(), mixins, configs);
        SwitchTimes.mark("update: adopt configs");
        return adoption;
    }

    private String start(Ready one) {
        ModManifest manifest = one.manifest();
        for (CarriedUpdates.Library carried : one.planned().whole().bundled()) {
            LOGGER.info("[Hotwire] {} is {} now, carried by {}", carried.manifest().id(),
                    carried.manifest().version(), manifest.id());
        }
        StringBuilder started = new StringBuilder(this.runAddedEntrypoints(manifest.id(), one.plan()));
        for (CarriedUpdates.Library carried : one.planned().whole().bundled()) {
            started.append(this.runAddedEntrypoints(carried.manifest().id(), carried.plan()));
        }
        SwitchTimes.mark("update: entrypoints");
        return started.toString();
    }

    private ModUpdater.Result finish(Ready one, SwitchApplier.ApplyResult applied, String started) {
        ModManifest manifest = one.manifest();
        Path incoming = one.planned().jar();
        List<String> updated = new ArrayList<>();
        updated.add(manifest.id());
        one.planned().whole().bundled().forEach(carried -> updated.add(carried.manifest().id()));
        LifecycleListeners.finishUpdate(updated);
        LOGGER.info("[Hotwire] {} is {} now: {} classes rebuilt, {} served as they load, {} new",
                manifest.id(), manifest.version(), applied.rebuilt().size(), applied.notLoaded().size(),
                one.plan().actions().stream().filter(action -> action.kind() == ClassAction.Kind.DEFINE).count());
        return new ModUpdater.Result.Updated(manifest.id(), manifest.name(), one.plan(), applied,
                (one.planned().running().equals(incoming) ? ""
                        : this.stay.queue(manifest, one.planned().running(), incoming, one.plan())) + started);
    }

    private String runAddedEntrypoints(String id, UpdatePlan plan) {
        Set<String> added = new HashSet<>();
        for (UpdateNotice notice : plan.notices()) {
            if (notice instanceof UpdateNotice.EntrypointRuns entrypoint) {
                added.add(entrypoint.key() + "=" + entrypoint.value());
            }
        }
        if (added.isEmpty()) {
            return "";
        }

        if (LoaderModList.isHidden(id)) {
            this.waiting.merge(id, Set.copyOf(added), (was, more) -> {
                Set<String> all = new HashSet<>(was);
                all.addAll(more);
                return Set.copyOf(all);
            });
            LOGGER.info("[Hotwire] {}'s new entrypoints {} run when it comes back on", id, added);
            return "";
        }
        return runStart(id, added);
    }

    static void runWaitingEntrypoints(Map<String, Set<String>> waiting, Predicate<String> on) {
        for (String id : List.copyOf(waiting.keySet())) {
            Set<String> added = on.test(id) ? waiting.remove(id) : null;
            if (added != null) {
                runStart(id, added);
            }
        }
    }

    private static String runStart(String id, Set<String> added) {
        List<Runnable> starts = new ArrayList<>();
        collectAdded(id, "preLaunch", PreLaunchEntrypoint.class, PreLaunchEntrypoint::onPreLaunch, added, starts);
        collectAdded(id, "main", ModInitializer.class, ModInitializer::onInitialize, added, starts);
        if (ModPolicy.getSide() == ModManifest.Environment.CLIENT) {
            collectAdded(id, "client", ClientModInitializer.class, ClientModInitializer::onInitializeClient, added,
                    starts);
        }

        if (starts.isEmpty()) {
            LOGGER.info("[Hotwire] {}'s new entrypoints {} are none Hotwire runs itself", id, added);
        }
        CompletableFuture<String> ran = new CompletableFuture<>();
        Games.getNow().runOnGame(() -> {
            List<String> ids = List.of(id);
            boolean ok = false;
            OpenOneConfig configs = OpenOneConfig.open();
            LifecycleListeners.prepareStart(ids);
            try {
                starts.forEach(Runnable::run);
                configs.markStarted();
                ok = true;
                ran.complete("");
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] {}'s new entrypoint threw", id, e);
                ran.complete(" Its new start-up code threw " + e + "; the rest of the update stands.");
            } finally {
                configs.close();
                LifecycleListeners.finishStart(ids, ok);
            }
        });
        try {
            return ran.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (ExecutionException | TimeoutException e) {
            return " Its new start-up code did not finish in time.";
        }
    }

    private static <T> void collectAdded(String id, String key, Class<T> type, Consumer<T> start, Set<String> added,
            List<Runnable> into) {
        for (EntrypointContainer<T> entry : FabricLoader.getInstance().getEntrypointContainers(key, type)) {
            if (entry.getProvider().getMetadata().getId().equals(id)
                    && added.contains(key + "=" + entry.getDefinition())) {
                into.add(() -> start.accept(entry.getEntrypoint()));
            }
        }
    }

    private static void collectChanged(Map<String, byte[]> entries, UpdatePlan plan, Map<String, byte[]> into) {
        for (ClassAction action : plan.actions()) {
            byte[] bytes = entries.get(action.className() + ".class");
            if (bytes != null && action.kind() != ClassAction.Kind.DEFINE) {
                into.put(action.className(), bytes);
            }
        }
    }

    private static void joinModList(String id, Path jar) {
        runAfterReplace(id, "the loader's mod list", () -> LoaderModList.replace(id, jar));

        Owners.learnJar(jar, id);
    }

    private static void runAfterReplace(String id, String what, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] {} is updated, but {} could not follow it", id, what, e);
        }
    }
}
