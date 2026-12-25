package dev.moon.hotwire.engine;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.config.HotwireSettings;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.report.GameLog;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.ServerRules;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.update.OwnedFiles;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.UpdateQueue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DisabledMods {
    private static final Logger LOGGER = LoggerFactory.getLogger(DisabledMods.class);

    public interface Adder {
        void add(Path jar, Consumer<ModAdder.Result> then);
    }

    private final InstalledMods installed;
    private final HotwireSettings settings;
    private final Path modsFolder;
    private final BiConsumer<String, Boolean> say;
    private final Adder adder;

    private final Runnable classPathChanged;

    private final ExecutorService renaming = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("hotwire-renames").daemon().factory());
    private volatile CompletableFuture<Void> renames = CompletableFuture.completedFuture(null);

    private boolean closing;

    private final List<PendingChange.OffAtStart> offAtStart;
    private final UpdateQueue queue;

    private final Map<String, Path> onAtNextStart = new ConcurrentHashMap<>();

    public DisabledMods(InstalledMods installed, HotwireSettings settings, Path modsFolder,
            BiConsumer<String, Boolean> say, Adder adder, Runnable classPathChanged, UpdateQueue queue) {
        this.installed = installed;
        this.queue = queue;
        this.offAtStart = installed.getOffAtStart();
        this.settings = settings;
        this.modsFolder = modsFolder;
        this.say = say;
        this.adder = adder;
        this.classPathChanged = classPathChanged;
    }

    public boolean isRenaming() {
        return !this.renames.isDone();
    }

    public void close() {
        synchronized (this) {
            this.closing = true;
        }
        this.awaitRenames();
        this.renaming.shutdown();

        Set<Path> done = new HashSet<>();
        for (PendingChange.OffAtStart off : this.offAtStart) {
            for (String id : off.ids()) {
                Path jar = this.installed.findFolderJarOf(id);
                if (jar == null || this.installed.isDisabled(id) || !done.add(jar) || !Files.exists(jar)) {
                    continue;
                }
                try {
                    Path renamed = this.nameOff(id, jar);
                    GameLog.LOGGER.info("[Hotwire] {} is off from the next start: {} is now {}", id, jar.getFileName(),
                            renamed.getFileName());
                } catch (IOException e) {
                    if (this.isLeftToTheClose(jar, false)) {
                        LOGGER.info("[Hotwire] {} is in use ({}); it gets its off mark once the game has ended",
                                jar.getFileName(), e.getMessage());
                    } else {
                        LOGGER.warn("[Hotwire] {} could not be turned off for the next start", id, e);
                    }
                }
            }
        }
    }

    public void turnOffAtNextStart(List<String> order, String who) {
        Path mods = this.modsFolder.toAbsolutePath().normalize();
        Set<String> waiting = this.findWaitingAtStart();
        List<String> ids = order.stream().filter(id -> {
            Path jar = this.installed.findFolderJarOf(id);
            return jar != null && this.installed.isTopLevel(id) && !this.installed.isDisabled(id)
                    && !OwnedFiles.isOwned(id) && !waiting.contains(id)
                    && mods.equals(jar.toAbsolutePath().normalize().getParent());
        }).toList();
        if (!ids.isEmpty()) {
            this.offAtStart.add(new PendingChange.OffAtStart(ids.getFirst(), who, ids));
        }
    }

    public void cancelOffAtNextStart(String id) {
        this.offAtStart.removeIf(off -> off.ids().contains(id));
        boolean dropped = true;
        while (dropped) {
            Set<String> waiting = this.findWaitingAtStart();
            Set<String> used = new HashSet<>();
            ModGraph graph = this.installed.getGraph();
            for (String mod : this.installed.getTopLevel()) {
                if (!waiting.contains(mod) && !this.installed.isDisabled(mod)) {
                    used.addAll(graph.getUses(mod));
                }
            }
            dropped = this.offAtStart.removeIf(off -> off.ids().stream().anyMatch(used::contains));
        }
    }

    public List<PendingChange.OffAtStart> getOffAtStart() {
        return List.copyOf(this.offAtStart);
    }

    private Set<String> findWaitingAtStart() {
        Set<String> waiting = new HashSet<>();
        this.offAtStart.forEach(off -> waiting.addAll(off.ids()));
        return waiting;
    }

    public boolean isDisabledSinceStart(String id) {
        return this.installed.isDisabledSinceStart(id);
    }

    public void restore(List<String> order) {
        this.awaitRenames();
        for (String id : order) {
            Path disabledJar = this.installed.isDisabled(id) ? this.installed.findFolderJarOf(id) : null;
            if (disabledJar == null) {
                Path jar = this.installed.findFolderJarOf(id);
                try {
                    if (jar != null) {
                        this.queue.dropInUse(jar.getFileName().toString());
                    }
                } catch (IOException e) {
                    LOGGER.warn("[Hotwire] {} is still set to go off at the close", id, e);
                }
                continue;
            }
            try {
                this.installed.onRestored(id, DisabledJars.restore(disabledJar,
                        this.installed.isRunningFromFolderJar(id), this.classPathChanged));
                LOGGER.info("[Hotwire] {} is restored for the on: {} has its name back", id,
                        disabledJar.getFileName());
            } catch (IOException e) {
                this.installed.onRestored(id, disabledJar);
                if (this.isLeftToTheClose(disabledJar, false)) {
                    LOGGER.info("[Hotwire] {} is in use ({}); it loses its off mark once the game has closed",
                            disabledJar.getFileName(), e.getMessage());
                    continue;
                }
                LOGGER.warn("[Hotwire] {} could not be restored for the on", id, e);
                this.say.accept(Lang.get("hotwire.switch.brought_back_failed", this.installed.nameOf(id),
                        e.getMessage()), true);
            }
        }
    }

    public CompletableFuture<ModAdder.Result> enableByAdd(String id) {
        this.awaitRenames();
        CompletableFuture<ModAdder.Result> ended = new CompletableFuture<>();
        ModAdder.Result waiting = this.findOnAtNextStart(id);
        if (waiting != null) {
            ended.complete(waiting);
            return ended;
        }
        Path disabledJar = this.installed.findJarOf(id);
        if (disabledJar == null) {
            ended.complete(new ModAdder.Result.Refused(Lang.get("hotwire.switch.not_installed", id)));
            return ended;
        }
        Path jar;
        try {
            jar = DisabledJars.rename(disabledJar);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not get its name back for its add", disabledJar.getFileName(), e);
            this.say.accept(Lang.get("hotwire.switch.failed_on", this.installed.nameOf(id), e.getMessage()), true);
            ended.complete(new ModAdder.Result.Refused(String.valueOf(e.getMessage())));
            return ended;
        }
        this.adder.add(jar, result -> {
            if (result instanceof ModAdder.Result.Added) {
                this.installed.onRestored(id, jar);
                this.dropOffAtClose(jar);
            } else {
                this.renameBackOrAtClose(id, jar, result);
            }
            ended.complete(result);
        });
        return ended;
    }

    public ModAdder.Result enableNow(String id, Function<Path, ModAdder.Result> add) {
        this.awaitRenames();
        ModAdder.Result waiting = this.findOnAtNextStart(id);
        if (waiting != null) {
            return waiting;
        }
        Path disabledJar = this.installed.findJarOf(id);
        if (disabledJar == null) {
            return new ModAdder.Result.Refused(Lang.get("hotwire.switch.not_installed", id));
        }
        Path jar;
        try {
            jar = DisabledJars.rename(disabledJar);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not get its name back for its add", disabledJar.getFileName(), e);
            return new ModAdder.Result.Refused(Lang.get("hotwire.switch.failed_on", this.installed.nameOf(id),
                    e.getMessage()));
        }
        ModAdder.Result result = add.apply(jar);
        if (result instanceof ModAdder.Result.Added) {
            this.installed.onRestored(id, jar);
            this.dropOffAtClose(jar);
            LOGGER.info("[Hotwire] {} is back from its kept-off jar, added with the world closed", id);
        } else {
            this.renameBackOrAtClose(id, jar, result);
        }
        return result;
    }

    public void disableAfter(ModSwitcher.Result result) {
        if (result instanceof ModSwitcher.Result.Done done && !isServers(done.plan().order())) {
            this.keepOff(done.plan().order());
        }
    }

    static boolean isServers(List<String> off) {
        return off.stream().anyMatch(ServerRules::isHeld);
    }

    public void keepOff(List<String> off) {
        if (this.settings.getOffLasts() != HotwireSettings.OffLasts.UNTIL_ON) {
            return;
        }
        Path mods = this.modsFolder.toAbsolutePath().normalize();
        List<String> ids = off.stream().filter(id -> {
            Path jar = this.installed.findFolderJarOf(id);
            return jar != null && this.installed.isTopLevel(id) && !this.installed.isDisabled(id)
                    && !OwnedFiles.isOwned(id) && mods.equals(jar.toAbsolutePath().normalize().getParent());
        }).toList();
        if (ids.isEmpty()) {
            return;
        }
        synchronized (this) {
            if (!this.closing) {
                this.renames = this.renames.thenRunAsync(() -> this.renameJars(ids), this.renaming);
                return;
            }
        }

        this.renameJars(ids);
    }

    private void renameJars(List<String> ids) {
        StringBuilder failed = new StringBuilder();
        for (String id : ids) {
            Path jar = this.installed.findFolderJarOf(id);
            if (jar == null || this.installed.isDisabled(id)) {
                continue;
            }
            try {
                this.installed.onDisabled(id, this.nameOff(id, jar));
                GameLog.LOGGER.info("[Hotwire] {} stays off: {} is now {}", id, jar.getFileName(), jar.getFileName()
                        + DisabledJars.SUFFIX);
            } catch (IOException | RuntimeException e) {
                if (this.isLeftToTheClose(jar, false)) {
                    LOGGER.info("[Hotwire] {} is in use in the game ({}); it gets its off mark once the game has "
                            + "closed", jar.getFileName(), e.getMessage());
                    continue;
                }
                LOGGER.warn("[Hotwire] {} could not be kept off past the close", id, e);
                failed.append(failed.isEmpty() ? "" : "; ").append(this.installed.nameOf(id)).append(": ")
                        .append(e.getMessage());
            }
        }
        LastingMods.sync();
        if (!failed.isEmpty()) {
            String said = Lang.get("hotwire.switch.kept_off_failed", failed);
            Games.getNow().runOnGame(() -> this.say.accept(said, true));
        }
    }

    private Path nameOff(String id, Path jar) throws IOException {
        Path off = DisabledJars.disable(jar, this.installed.isRunningFromFolderJar(id));
        this.queue.dropInUse(String.valueOf(off.getFileName()));
        return off;
    }

    boolean isLeftToTheClose(Path jar, boolean removal) {
        if (!Files.exists(jar)) {
            return false;
        }
        try {
            this.queue.addInUse(jar.getFileName().toString(), removal);
            return true;
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not be left to the close", jar.getFileName(), e);
            return false;
        }
    }

    public void enableAtNextStart(Path jar) {
        Path disabled = jar.resolveSibling(jar.getFileName() + DisabledJars.SUFFIX);
        if (Files.isRegularFile(disabled) && !Files.exists(jar)) {
            this.awaitRenames();
            try {
                DisabledJars.rename(disabled);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] {} could not get its name back for the next start", disabled.getFileName(), e);
                return;
            }
        } else {
            ModManifest left = Files.isRegularFile(jar) ? JarLookup.findManifest(jar) : null;
            if (left == null || !this.installed.isDisabledSinceStart(left.id())) {
                return;
            }
        }
        this.dropOffAtClose(jar);

        ModManifest manifest = JarLookup.findManifest(jar);
        if (manifest != null) {
            this.onAtNextStart.put(manifest.id(), jar);
            this.cancelOffAtNextStart(manifest.id());
        }
        LastingMods.syncSoon();
        LOGGER.info("[Hotwire] {} is named on again and loads at the next start", jar.getFileName());
    }

    private ModAdder.@Nullable Result findOnAtNextStart(String id) {
        Path jar = this.onAtNextStart.get(id);
        if (jar == null) {
            return null;
        }
        String name = String.valueOf(jar.getFileName());
        ModAdder.Result queued = new ModAdder.Result.Queued(id, Lang.get("hotwire.folder.next_start", name));
        this.say.accept(ModAdder.describe(queued), false);
        return queued;
    }

    private void dropOffAtClose(Path jar) {
        try {
            this.queue.dropInUse(jar.getFileName().toString());
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} is still set to go off at the close", jar.getFileName(), e);
        }
    }

    private void renameBackOrAtClose(String id, Path jar, ModAdder.Result result) {
        if (!this.installed.isDisabled(id)) {
            LOGGER.info("[Hotwire] {} did not go in again: it is in already", jar.getFileName());
            return;
        }
        if (result instanceof ModAdder.Result.Failed failed && failed.leftBehind()
                && this.isLeftToTheClose(jar, false)) {
            LOGGER.info("[Hotwire] {} did not go in but stays in the game until it closes; it gets its off mark then",
                    jar.getFileName());
            return;
        }
        try {
            DisabledJars.renameBack(jar);
        } catch (IOException e) {
            if (this.isLeftToTheClose(jar, false)) {
                LOGGER.info("[Hotwire] {} did not go in and is in use in the game ({}); it gets its off mark once the"
                        + " game has closed", jar.getFileName(), e.getMessage());
                return;
            }
            LOGGER.warn("[Hotwire] {} did not go in and could not be renamed off again", jar.getFileName(), e);
        }
    }

    void awaitRenames() {
        try {
            this.renames.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.warn("[Hotwire] the renames of mods kept off did not finish: {}", e.toString());
        }
    }
}
