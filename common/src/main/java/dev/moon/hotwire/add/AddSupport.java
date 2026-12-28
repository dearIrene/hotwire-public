package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.engine.InstalledMods;
import dev.moon.hotwire.engine.LastingMods;
import dev.moon.hotwire.engine.ModPolicy;
import dev.moon.hotwire.jar.FileHashes;
import dev.moon.hotwire.jar.JarLookup;
import dev.moon.hotwire.jar.ModJar;
import dev.moon.hotwire.jar.ModJarException;
import dev.moon.hotwire.jar.ModJarReader;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.plan.ModGraph;
import dev.moon.hotwire.plan.SwitchPlanner;
import dev.moon.hotwire.redefine.OpenGameClasses;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.Report;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.PlayerMessages;
import dev.moon.hotwire.switching.SwitchApplier;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.AddMode;
import dev.moon.hotwire.ui.AddPreview;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.widgets.IconSource;
import dev.moon.hotwire.update.OwnedFiles;
import dev.moon.hotwire.update.PendingChange;
import dev.moon.hotwire.update.UpdateFolders;
import dev.moon.hotwire.update.UpdateQueue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AddSupport implements ModAdder.Engine {
    private static final Logger LOGGER = LoggerFactory.getLogger(AddSupport.class);
    private final InstalledMods installed;
    private final SwitchApplier applier;
    private final ModSwitcher switcher;
    private final SwitchApplier.Game classes;
    private final GameReports reports;
    private final Path addedJarsFolder;
    private static final String RUN_COPIES = "run";
    private static final String COPIED = " Its jar was copied into your mods folder, so it starts with the game too;"
            + " undo that from Pending tasks.";
    private final UpdateFolders folders;
    private final UpdateQueue queue;
    private final ModAdder adder;
    private final AddGame game;
    private final IconSource icons;
    private final Function<List<String>, ModSwitcher.Result> takeOut;
    private final Function<List<String>, ModSwitcher.Result> takeBack;
    private final Map<String, PendingChange.Copied> copied = new ConcurrentHashMap<>();
    private volatile @Nullable Function<List<String>, ModSwitcher.Result> turnOn;

    private final Map<String, String> copiedSha = new ConcurrentHashMap<>();

    private final Runnable afterAdd;

    private final Map<String, Path> copiedFrom = new ConcurrentHashMap<>();

    public AddSupport(InstalledMods installed, SwitchApplier applier, ModSwitcher switcher,
            SwitchApplier.Game classes, GameReports reports, Path gameDir, UpdateFolders folders, UpdateQueue queue,
            IconSource icons, AddGame game, Function<List<String>, ModSwitcher.Result> takeOut,
            Function<List<String>, ModSwitcher.Result> takeBack, Runnable afterAdd) {
        this.afterAdd = afterAdd;
        this.installed = installed;
        this.takeOut = takeOut;
        this.takeBack = takeBack;
        this.icons = icons;
        this.applier = applier;
        this.switcher = switcher;
        this.classes = classes;
        this.reports = reports;
        this.addedJarsFolder = gameDir.resolve("hotwire").resolve("added");
        clearRunCopies(this.addedJarsFolder.resolve(RUN_COPIES));
        this.folders = folders;
        this.queue = queue;
        this.game = game;
        this.adder = new ModAdder(this, game);
    }

    @Override
    public Path findRunCopy(Path jar) throws IOException {
        Path picked = jar.toAbsolutePath().normalize();
        Path own = Objects.requireNonNull(this.addedJarsFolder.getParent()).toAbsolutePath().normalize();
        if (picked.startsWith(this.folders.mods().toAbsolutePath().normalize()) || picked.startsWith(own)) {
            return jar;
        }
        Path copy = this.addedJarsFolder.resolve(RUN_COPIES).resolve(FileHashes.findSha256(picked).substring(0, 16))
                .resolve(String.valueOf(picked.getFileName()));
        if (!Files.isRegularFile(copy)) {
            Files.createDirectories(copy.getParent());
            AtomicFiles.copy(picked, copy);
        }
        return copy;
    }

    private static void clearRunCopies(Path folder) {
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (Stream<Path> all = Files.walk(folder)) {
            for (Path one : all.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    AtomicFiles.deleteIfExists(one);
                } catch (IOException e) {
                    LOGGER.debug("[Hotwire] {} stays: {}", one, e.toString());
                }
            }
        } catch (IOException e) {
            LOGGER.debug("[Hotwire] the run copies of earlier sessions stay: {}", e.toString());
        }
    }

    public AddPreview preview(Path jar) {
        return this.preview(jar, List.of());
    }

    public AddPreview preview(Path jar, List<Path> with) {
        AddPreview preview = this.adder.preview(jar, with);
        if (preview.mode() == AddMode.REFUSED) {
            return preview;
        }
        AddPreview shown = preview.withIcon(this.icons.ofJar(jar)).withWarning(AddFirstLook.findConflictWarning(jar));

        if (!shown.lateReach().isEmpty() || !shown.warning().isEmpty()) {
            LOGGER.info("[Hotwire] the add window of {} gives a heads-up:{}{}", jar.getFileName(),
                    shown.lateReach().isEmpty() ? "" : " constructor hooks that miss objects made already, on "
                            + shown.lateReach(), shown.warning().isEmpty() ? "" : " " + shown.warning());
        }
        return shown;
    }

    public ModAdder.Result queue(Path jar) {
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.LATER_ADD,
                String.valueOf(jar.getFileName()));

        Optional<String> plain = AddFirstLook.findRefusal(jar);
        if (plain.isPresent()) {
            journal.end(ActionJournal.Outcome.REFUSED);
            return new ModAdder.Result.Refused(plain.get());
        }
        try {
            ModManifest read = ModJarReader.read(jar).manifest();

            if (!ModPolicy.isHotwire(read.id()) && this.isInstalled(read.id()) && !this.isDeleted(read.id())) {
                journal.end(ActionJournal.Outcome.REFUSED, "installed");
                return new ModAdder.Result.Refused(Lang.get("hotwire.add.queue.installed", read.name()));
            }
            Optional<String> queued = AddFirstLook.findRefusalWithQueued(read, this.queue.getEntries().stream()
                    .map(entry -> Path.of(entry.stagedJar())).toList());
            if (queued.isPresent()) {
                journal.end(ActionJournal.Outcome.REFUSED, "breaks a queued one");
                return new ModAdder.Result.Refused(queued.get());
            }
            ModManifest manifest = this.queueJar(jar);
            journal.end(ActionJournal.Outcome.QUEUED, manifest.id());
            return new ModAdder.Result.Queued(manifest.id(), Lang.get("hotwire.add.queued", manifest.name(),
                    manifest.version()));
        } catch (ModJarException | IOException e) {
            journal.end(ActionJournal.Outcome.FAILED, e.getClass().getSimpleName());
            return new ModAdder.Result.Failed(Lang.get("hotwire.add.queue_failed", jar.getFileName(), e.getMessage()),
                    e);
        }
    }

    @Override
    public Set<String> findQueuedIds() {
        Set<String> ids = new HashSet<>();
        this.queue.getEntries().forEach(entry -> ids.add(entry.modId()));
        return ids;
    }

    public boolean isInstalledJar(Path jar) {
        ModManifest manifest = JarLookup.findManifest(jar);
        return manifest != null && !ModPolicy.isHotwire(manifest.id()) && this.isInstalled(manifest.id());
    }

    @Override
    public void showAddStep(int at) {
        this.switcher.getProgress().stepAdding(at);
    }

    public String copyIntoMods(Path jar) {
        Path mods = this.folders.mods().toAbsolutePath().normalize();
        if (jar.toAbsolutePath().normalize().startsWith(mods)) {
            return "";
        }
        try {
            Path target = mods.resolve(String.valueOf(jar.getFileName()));
            ModManifest manifest = JarLookup.getManifest(jar);

            if (OwnedFiles.isOwned(manifest.id())) {
                return "";
            }

            PendingChange.Copied before = this.copied.get(manifest.id());
            if (before != null && Files.isRegularFile(mods.resolve(before.jar()))
                    && Files.mismatch(mods.resolve(before.jar()), jar) == -1) {
                return COPIED;
            }

            if (Files.exists(target) && !Files.isSameFile(target, jar)) {
                if (Files.mismatch(target, jar) == -1) {
                    return "";
                }
                ModManifest there = JarLookup.findManifest(target);
                if (there != null && there.id().equals(manifest.id())) {
                    return " A file named " + jar.getFileName() + " is in your mods folder already, so its jar was"
                            + " not copied there: copy it there yourself to have the mod at the next launch.";
                }
                String name = String.valueOf(jar.getFileName()).replaceFirst("(?i)\\.jar$", "");
                for (int copy = 2; Files.exists(target); copy++) {
                    target = mods.resolve(name + " (" + copy + ").jar");
                }
            }

            AtomicFiles.copy(jar, target);
            this.copied.put(manifest.id(), new PendingChange.Copied(manifest.id(), manifest.name(),
                    String.valueOf(target.getFileName())));
            this.copiedFrom.put(manifest.id(), jar.toAbsolutePath());
            String hash = FileHashes.findSha256(target);
            this.copiedSha.put(manifest.id(), hash);

            this.queue.addApplied(new UpdateQueue.AppliedJar(manifest.id(), manifest.name(), "", manifest.version(),
                    String.valueOf(target.getFileName()), hash, "", System.currentTimeMillis(), mods.toString()));
            this.installed.onMoved(manifest.id(), target);
            LastingMods.sync();
            return COPIED;
        } catch (IOException | ModJarException e) {
            return " Its jar could not be copied into your mods folder (" + e.getMessage() + "): copy it there to have"
                    + " the mod at the next launch.";
        }
    }

    public String copyIntoMods(List<Path> jars) {
        String said = "";
        for (Path jar : jars) {
            if (!jar.equals(jars.getLast()) && this.isInModsAlready(jar)) {
                continue;
            }
            said = this.copyIntoMods(jar);
            if (!said.isEmpty() && !said.equals(COPIED)) {
                break;
            }
        }
        return said;
    }

    private boolean isInModsAlready(Path jar) {
        ModManifest manifest = JarLookup.findManifest(jar);
        Path running = manifest == null ? null : this.installed.findJarNow(manifest.id());
        return running != null && Files.isRegularFile(running)
                && running.toAbsolutePath().normalize().startsWith(this.folders.mods().toAbsolutePath().normalize());
    }

    public boolean setsUpOnJoin(Path jar) {
        return JoinHooks.isIn(jar);
    }

    public List<PendingChange> getCopied() {
        return List.copyOf(this.copied.values());
    }

    public void removeCopy(String id) throws IOException {
        PendingChange.Copied copy = this.copied.get(id);
        if (copy != null) {
            List<String> needing = this.installed.findNeeding(id);
            if (!needing.isEmpty()) {
                throw new IOException(Lang.get("hotwire.delete.needed", copy.name(),
                        PlayerMessages.joinNames(needing, this.installed::nameOf)));
            }
            Path file = this.folders.mods().resolve(copy.jar());
            String made = this.copiedSha.get(id);
            if (Files.isRegularFile(file) && (made == null || FileHashes.findSha256(file).equals(made))) {
                AtomicFiles.delete(file);
                LastingMods.sync();
            }
            this.copied.remove(id);
            this.copiedSha.remove(id);
            this.queue.dropApplied(id);
            Path from = this.copiedFrom.remove(id);
            if (from != null) {
                this.installed.onCopyTakenBack(id, from);
            }
        }
    }

    private ModManifest queueJar(Path jar) throws ModJarException, IOException {
        ModManifest manifest = JarLookup.getManifest(jar);
        Path staged = UpdateQueue.putInStaging(this.folders.staging(), jar, false);

        Path running = this.findRunningJar(manifest.id());
        this.queue.add(new UpdateQueue.Entry(manifest.id(), manifest.name(), "", manifest.version(),
                running == null ? "" : String.valueOf(running.getFileName()),
                running == null ? "" : FileHashes.findSha256(running),
                staged.toAbsolutePath().toString(), FileHashes.findSha256(staged), "",
                System.currentTimeMillis()));
        return manifest;
    }

    private @Nullable Path findRunningJar(String id) {
        return findFolderJar(this.folders.mods(), id);
    }

    public static @Nullable Path findFolderJar(Path mods, String id) {
        return FabricLoader.getInstance().getModContainer(id).map(ModContainer::getOrigin)
                .filter(origin -> origin.getKind() == ModOrigin.Kind.PATH && !origin.getPaths().isEmpty())
                .map(origin -> origin.getPaths().get(0).toAbsolutePath().normalize())
                .filter(jar -> Files.isRegularFile(jar) && isSameFolder(mods, jar.getParent())).orElse(null);
    }

    private static boolean isSameFolder(Path mods, @Nullable Path folder) {
        if (folder == null) {
            return false;
        }
        try {
            return Files.isSameFile(mods, folder);
        } catch (IOException e) {
            return mods.toAbsolutePath().normalize().equals(folder);
        }
    }

    public ModAdder.@Nullable Result restoreDeleted(Path jar, Function<List<String>, ModSwitcher.Result> turnOn) {
        ModManifest manifest = JarLookup.findManifest(jar);
        if (manifest == null || !this.installed.isDeleted(manifest.id())) {
            return null;
        }
        String id = manifest.id();

        if (!this.installed.find(id).map(ModManifest::version).orElse("").equals(manifest.version())) {
            return this.queue(jar);
        }
        Path mods = this.folders.mods().toAbsolutePath().normalize();
        Path target = jar.toAbsolutePath().normalize().startsWith(mods) ? jar
                : mods.resolve(String.valueOf(jar.getFileName()));
        try {
            if (!target.equals(jar) && Files.exists(target) && Files.mismatch(target, jar) >= 0) {
                return new ModAdder.Result.Refused(Lang.get("hotwire.add.name_taken", target.getFileName(),
                        manifest.name()));
            }
            if (!target.equals(jar)) {
                AtomicFiles.copy(jar, target);
            }
        } catch (IOException e) {
            return new ModAdder.Result.Failed(Lang.get("hotwire.add.queue_failed", jar.getFileName(),
                    e.getMessage()), e);
        }
        this.installed.onBroughtBack(id, target);
        LOGGER.info("[Hotwire] {} is back from its delete: {} is in the mods folder again", id, target.getFileName());
        return new ModAdder.Result.Added(List.of(id), manifest.name(), turnOn.apply(List.of(id)));
    }

    public ModAdder.Result add(Path jar, Function<String, String> nameOf) {
        return this.addTogether(List.of(jar), nameOf);
    }

    public ModAdder.Result addTogether(List<Path> jars, Function<String, String> nameOf) {
        long start = System.nanoTime();
        String names = jars.stream().map(jar -> String.valueOf(jar.getFileName())).collect(Collectors.joining("+"));
        ActionJournal.Entry journal = ActionJournal.get().begin(ActionJournal.Action.ADD, names);

        Telemetry.nameMods(journal, jars.stream().map(JarLookup::findManifest).filter(Objects::nonNull)
                .map(ModManifest::id).toList());
        this.reports.onBegun(Report.Operation.ADD, names);

        Map<Path, ModJar> reads = new LinkedHashMap<>();
        this.adder.dropChanged();
        for (Path jar : jars) {
            try {
                reads.put(jar, this.adder.readJar(jar));
            } catch (ModJarException e) {
                LOGGER.info("[Hotwire] {} could not be read before its add: {}", jar.getFileName(), e.toString());
            }
        }
        ModAdder.Result result;
        try {
            result = this.adder.add(jars, nameOf, Set.of(), ids -> null);
        } catch (RuntimeException e) {
            journal.endThrown();
            throw e;
        } finally {
            this.reports.onEnded();
        }
        endJournal(journal, result);
        long millis = (System.nanoTime() - start) / 1_000_000;
        if (result instanceof ModAdder.Result.Added added) {
            this.reports.onAdded(added.ids(), added.switched(), millis);
        } else if (result instanceof ModAdder.Result.Failed failed) {
            this.reports.onAddFailed(names, failed.cause(), millis);
        }
        if (result instanceof ModAdder.Result.Added added) {
            this.installed.onAddedTogether(reads, added.ids());
            this.afterAdd.run();
        }
        return result;
    }

    public ModAdder.Result addAroundReopen(Supplier<ModAdder.Result> add, boolean byPlayer, List<Path> jars) {
        List<String> made = jars.reversed().stream().map(JarLookup::findManifest).filter(Objects::nonNull)
                .map(ModManifest::id).filter(id -> !this.copied.containsKey(id)).toList();
        ModAdder.Result result = this.game.addAroundReopen(() -> {
            ModAdder.Result in = add.get();
            if (in instanceof ModAdder.Result.Added) {
                this.copyIntoMods(jars);
            }
            return in;
        }, byPlayer, (added, why) -> {
            made.forEach(this::takeBackCopy);
            return this.adder.takeBackFromWorld(added, why);
        });
        if (!(result instanceof ModAdder.Result.Added)) {
            made.forEach(this::takeBackCopy);
        }
        return result;
    }

    private void takeBackCopy(String id) {
        try {
            this.removeCopy(id);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the copy of {} in the mods folder could not be taken back", id, e);
        }
    }

    public static void endJournal(ActionJournal.Entry journal, ModAdder.Result result) {
        switch (result) {
            case ModAdder.Result.Added added -> journal.end(added.switched() instanceof ModSwitcher.Result.Done
                    ? ActionJournal.Outcome.DONE : ActionJournal.Outcome.FAILED, "as " + String.join("+", added.ids()));
            case ModAdder.Result.Queued queued -> journal.end(ActionJournal.Outcome.QUEUED, queued.id());
            case ModAdder.Result.Refused refused -> journal.end(ActionJournal.Outcome.REFUSED,
                    refused.restartOnly() ? "restart" : "");
            case ModAdder.Result.Failed failed when ModAdder.isWorldBuilt(result) -> journal.end(
                    ActionJournal.Outcome.REFUSED, "reopen");
            case ModAdder.Result.Failed failed when ModAdder.isRestartOnly(result) -> journal.end(
                    ActionJournal.Outcome.REFUSED, "restart");
            case ModAdder.Result.Failed failed -> journal.end(failed.leftBehind() ? ActionJournal.Outcome.FAILED
                    : ActionJournal.Outcome.REVERTED);
        }
    }

    @Override
    public boolean isInstalled(String id) {
        return this.installed.isInstalled(id) || FabricLoader.getInstance().isModLoaded(id);
    }

    @Override
    public ModSwitcher.Result turnOnNeeded(List<String> ids) {
        Function<List<String>, ModSwitcher.Result> on = this.turnOn;
        return on == null ? this.switcher.turnOn(ids) : on.apply(ids);
    }

    public void turnOnWith(Function<List<String>, ModSwitcher.Result> on) {
        this.turnOn = on;
    }

    @Override
    public boolean isDeleted(String id) {
        return this.installed.isDeleted(id);
    }

    @Override
    public ModGraph makeGraphWith(List<ModJar> added) {
        return this.installed.makeGraphWith(added);
    }

    @Override
    public Path getAddedJarsFolder() {
        return this.addedJarsFolder;
    }

    @Override
    public void rememberParts(List<ModJar> parts) {
        this.installed.rememberParts(parts);
    }

    @Override
    public SwitchPlanner makePlannerFor(ModGraph graph, boolean isInstalling, Set<String> back) {
        return ModPolicy.makePlannerFor(graph, isInstalling, back);
    }

    @Override
    public SwitchApplier getApplier() {
        return this.applier;
    }

    @Override
    public ModSwitcher getSwitcher() {
        return this.switcher;
    }

    @Override
    public ModSwitcher.Result takeOut(List<String> ids) {
        return this.takeOut.apply(ids);
    }

    @Override
    public ModSwitcher.Result takeBackFailedStart(List<String> ids) {
        return this.takeBack.apply(ids);
    }

    public ModAdder getAdder() {
        return this.adder;
    }

    @Override
    public boolean isLoaded(String internalName) {
        return this.classes.findLoaded(internalName) != null;
    }

    @Override
    public void forgetClassReads() {
        this.classes.forgetOriginalBytes();
        this.applier.getRebuilder().copy().readAgain();
    }

    @Override
    public @Nullable Class<?> findLoaded(String internalName) {
        return this.classes.findLoaded(internalName);
    }

    @Override
    public int getModifiers(String internalName) {
        byte[] original = this.classes.findOriginalBytes(internalName);

        if (original == null) {
            Class<?> loaded = this.classes.findLoaded(internalName);
            return loaded == null ? Opcodes.ACC_PUBLIC : findAccessOf(loaded);
        }
        ClassHeader header = ClassHeader.of(original);
        int access = header.access() | ("java/lang/Record".equals(header.superName()) ? Opcodes.ACC_RECORD : 0);
        return OpenGameClasses.isOpened(internalName) ? access & ~Opcodes.ACC_FINAL : access;
    }

    static int findAccessOf(Class<?> type) {
        int declared = type.getModifiers();
        int access = declared & (Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT);
        if ((declared & Opcodes.ACC_PROTECTED) != 0) {
            access |= Opcodes.ACC_PUBLIC;
        }
        return access | (type.isRecord() ? Opcodes.ACC_RECORD : 0) | (type.isEnum() ? Opcodes.ACC_ENUM : 0)
                | (type.isAnnotation() ? Opcodes.ACC_ANNOTATION : 0);
    }

    @Override
    public ModManifest.Environment getSide() {
        return ModPolicy.getSide();
    }

    @Override
    public boolean isInWorld() {
        return this.classes.isInWorld();
    }

    @Override
    public OptionalInt findModifiers(String owner, String name, String desc) {
        byte[] bytes = this.classes.findOriginalBytes(owner);
        if (bytes == null) {
            return OptionalInt.empty();
        }
        ClassHeader header = ClassHeader.of(bytes);
        ClassHeader.Member method = header.findMethod(name, desc);
        if (method != null) {
            return OptionalInt.of(method.access());
        }
        ClassHeader.Member field = header.findField(name, desc);
        return field == null ? OptionalInt.empty() : OptionalInt.of(field.access());
    }

    @Override
    public @Nullable String findSuperOf(String owner) {
        byte[] bytes = this.classes.findOriginalBytes(owner);
        return bytes == null ? null : ClassHeader.of(bytes).superName();
    }

    static Optional<String> findAgentRefusal(String name, JarUseReader.@Nullable JarClasses classes) {
        if (classes != null && classes.classes().values().stream().anyMatch(AddSupport::isInstrumenting)) {
            return Optional.of(name + " changes the game's classes in the JVM itself, which nothing takes back out"
                    + " while the game runs.");
        }
        return Optional.empty();
    }

    private static boolean isInstrumenting(byte[] bytes) {
        String pool = new String(bytes, StandardCharsets.ISO_8859_1);
        return pool.contains("com/sun/tools/attach/VirtualMachine")
                || pool.contains("net/bytebuddy/agent/ByteBuddyAgent");
    }
}
