package dev.moon.hotwire.update;

import com.google.gson.JsonParseException;
import dev.moon.hotwire.concurrent.AheadWork;
import dev.moon.hotwire.telemetry.Telemetry;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.Version;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SwapAtClose {
    public static final String LAST_LOGS = "last-close.log";
    private static final Logger LOGGER = LoggerFactory.getLogger(SwapAtClose.class);
    private static final String SWAPPER = "dev/moon/hotwire/update/JarSwapper.class";

    private static final String CORE = "META-INF/jars/hotwire-core.jar";

    private final UpdateQueue queue;
    private final UpdateFolders folders;
    private final Path hotwireJar;
    private final Path swapperCopy;
    private boolean started;

    private boolean placesNow = ANDROID;

    private boolean inProcess;

    private static final long STARTED_MILLIS = 1500;

    private static final boolean ANDROID = System.getenv("ANDROID_ROOT") != null
            || Files.isRegularFile(Path.of("/system/build.prop"))
            || System.getProperty("os.version", "").toLowerCase(Locale.ROOT).contains("android");

    private static volatile @Nullable Runnable atGameStop;

    public SwapAtClose(UpdateQueue queue, UpdateFolders folders, Path hotwireJar) {
        this.queue = queue;
        this.folders = folders;
        this.hotwireJar = hotwireJar;
        this.swapperCopy = folders.swapperJar();
    }

    public void arm() {
        try {
            this.queue.dropInUse(null);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the jars left to an earlier close are still listed: {}", e.toString());
        }
        Runtime.getRuntime().addShutdownHook(new Thread(this::start, "Hotwire swapper launch"));
        Runtime.getRuntime().addShutdownHook(new Thread(this::watchClose, "Hotwire close watch launch"));

        this.queue.setOnAdded(() -> Thread.ofPlatform().name("hotwire-swapper-start").daemon().start(this::start));
        if (!this.queue.getEntries().isEmpty()) {
            Thread.ofPlatform().name("Hotwire swapper launch").daemon().start(this::start);
        }
    }

    public void startForReverts() {
        this.start();
    }

    private void start() {
        this.startWith(SwapAtClose::findJava);
    }

    synchronized void startWith(Supplier<Optional<String>> javaOnDisk) {
        if (this.placesNow) {
            this.placeNewJarsNow();
        }
        List<UpdateQueue.Entry> entries = this.queue.getEntries();
        if (this.started || (entries.isEmpty() && this.queue.getReverts().isEmpty()
                && this.queue.getInUse(false).isEmpty() && this.queue.getInUse(true).isEmpty())) {
            return;
        }
        Optional<String> java = javaOnDisk.get();
        if (java.isEmpty()) {
            LOGGER.error("[Hotwire] the running Java is not known; {} queued updates go in as the game closes",
                    entries.size());
            this.swapInProcess(true);
            return;
        }
        try {
            try {
                copySwapper(this.hotwireJar, this.swapperCopy);
            } catch (FileSystemException held) {
                if (!Files.isRegularFile(this.swapperCopy)) {
                    throw held;
                }
                LOGGER.info("[Hotwire] the swapper's copy is in use, so the one there runs: {}", held.toString());
            }
            Files.write(this.folders.swapperFolders(), List.of(this.folders.queueFile().toAbsolutePath().toString(),
                    this.folders.mods().toAbsolutePath().toString(),
                    this.folders.replaced().toAbsolutePath().toString(),
                    FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("store").toAbsolutePath()
                            .toString()));
            Process swapper = null;
            IOException refused = null;

            for (String each : findJavas()) {
                try {
                    swapper = new ProcessBuilder(each, "-Xmx16m", "-XX:+UseSerialGC",
                            "-XX:TieredStopAtLevel=1", "-cp", this.copyClassPath(), JarSwapper.class.getName(),
                            Long.toString(ProcessHandle.current().pid()))
                            .directory(this.folders.swapper().toFile())
                            .redirectErrorStream(true)
                            .redirectOutput(this.folders.swapperLog().toFile())
                            .start();
                    break;
                } catch (IOException e) {
                    if (refused != null) {
                        e.addSuppressed(refused);
                    }
                    refused = e;
                }
            }
            if (swapper == null) {
                throw refused != null ? refused : new IOException("no Java to run the swapper with");
            }
            this.started = true;

            if (swapper.waitFor(STARTED_MILLIS, TimeUnit.MILLISECONDS)) {
                String said;
                try {
                    said = Files.readString(this.folders.swapperLog()).strip().lines().findFirst().orElse("nothing");
                } catch (IOException e) {
                    said = "nothing that could be read";
                }

                if (File.separatorChar == '\\') {
                    LOGGER.warn("[Hotwire] the swapper ended at once (exit {}, saying {}); queued updates go in as"
                            + " the game closes", swapper.exitValue(), new Telemetry.Plain(said));
                } else {
                    LOGGER.info("[Hotwire] the swapper ended at once (exit {}, saying {}); queued updates go in as"
                            + " the game closes", swapper.exitValue(), said);
                }
                this.swapInProcess(ANDROID);
                return;
            }
            LOGGER.info("[Hotwire] the swapper waits to put what is queued in place once the game ends ({} now)",
                    entries.size());
        } catch (IOException e) {
            LOGGER.error("[Hotwire] the swapper could not start; {} queued updates go in as the game closes",
                    entries.size(), e);
            this.swapInProcess(ANDROID);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void placeNewJarsNow() {
        List<UpdateQueue.Entry> entries = this.queue.getEntries();
        if (entries.isEmpty() || !entries.stream().allMatch(entry -> entry.runningJar().isEmpty()
                || this.queue.isPlacedEarly(entry.modId()))) {
            return;
        }
        entries.forEach(entry -> this.queue.markPlacedEarly(entry.modId()));
        try {
            JarSwapper.swap(this.queue, JarSwapper.findLasting(this.folders.mods()), this.folders.replaced());
            LOGGER.info("[Hotwire] {} queued mods went into the mods folder now, for the next start", entries.size());
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Hotwire] the queued mods could not go into the mods folder now; they wait for the close", e);
        }
    }

    private void swapInProcess(boolean appOnly) {
        if (this.inProcess) {
            return;
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            this.placesNow = true;
            this.placeNewJarsNow();
            return;
        }
        if (appOnly) {
            this.placesNow = true;
            this.placeNewJarsNow();
        }
        this.inProcess = true;
        this.started = true;
        AtomicBoolean once = new AtomicBoolean();
        Runnable swap = () -> {
            if (!once.compareAndSet(false, true)) {
                return;
            }
            try {
                swapHere(this.queue, this.folders);
            } catch (IOException | RuntimeException e) {
                LOGGER.error("[Hotwire] the queued jars could not be put in place as the game closed", e);
            }
        };

        if (appOnly) {
            atGameStop = swap;
        }
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(swap, "Hotwire swap in the game"));
        } catch (IllegalStateException closing) {
            swap.run();
        }
    }

    static void swapHere(UpdateQueue queue, UpdateFolders folders) throws IOException {
        List<String> left = JarSwapper.moveInRounds(queue, folders.mods(), folders.replaced(), () -> false);
        LOGGER.info("[Hotwire] the queued jars were put in place as the game closed{}", left.isEmpty() ? ""
                : ", but not " + left);
    }

    public static void onGameStop() {
        Runnable swap = atGameStop;
        if (swap != null) {
            swap.run();
        }
    }

    private synchronized void watchClose() {
        if (!AheadWork.isAsked()) {
            return;
        }
        Optional<String> java = findJava();
        if (java.isEmpty()) {
            return;
        }
        try {
            try {
                copySwapper(this.hotwireJar, this.swapperCopy);
            } catch (IOException running) {
            }
            new ProcessBuilder(java.get(), "-Xmx16m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-cp",
                    this.swapperCopy.getFileName().toString(), CloseWatch.class.getName(),
                    Long.toString(ProcessHandle.current().pid()))
                    .directory(this.folders.swapper().toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(this.folders.swapperLog().resolveSibling("close-watch.log").toFile())
                    .start();
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the close watch could not start: {}", e.toString());
        }
    }

    static void copySwapper(Path hotwireJar, Path to) throws IOException {
        Files.createDirectories(to.getParent());
        Path own = findOwnJar();
        if (own != null) {
            Files.copy(own, to, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        try (ZipFile outer = new ZipFile(hotwireJar.toFile())) {
            ZipEntry core = outer.getEntry(CORE);
            if (core != null) {
                try (InputStream in = outer.getInputStream(core)) {
                    Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            }
        }
        Files.copy(hotwireJar, to, StandardCopyOption.REPLACE_EXISTING);
    }

    public static boolean canRunFrom(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(SWAPPER) != null || zip.getEntry(CORE) != null;
        } catch (IOException e) {
            return false;
        }
    }

    private static @Nullable Path findOwnJar() {
        CodeSource source = JarSwapper.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            return null;
        }
        try {
            Path home = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(home)) {
                return null;
            }
            try (ZipFile zip = new ZipFile(home.toFile())) {
                return zip.getEntry(SWAPPER) != null ? home : null;
            }
        } catch (URISyntaxException | IOException | RuntimeException e) {
            return null;
        }
    }

    String copyClassPath() throws IOException {
        List<String> entries = new ArrayList<>();
        entries.add(this.swapperCopy.getFileName().toString());
        List<Path> copies = this.folders.swapperLibraries();
        copyLibrary(JsonParseException.class, copies.get(0), entries);
        copyLibrary(Logger.class, copies.get(1), entries);
        try {
            copyLibrary(Version.class, copies.get(2), entries);
        } catch (IOException | RuntimeException e) {
        }
        return String.join(File.pathSeparator, entries);
    }

    private static void copyLibrary(Class<?> of, Path copy, List<String> entries) throws IOException {
        CodeSource source = of.getProtectionDomain().getCodeSource();
        if (source != null) {
            Files.copy(Path.of(URI.create(source.getLocation().toString())), copy, StandardCopyOption.REPLACE_EXISTING);
            entries.add(copy.getFileName().toString());
        }
    }

    private static List<String> findJavas() {
        Set<String> found = new LinkedHashSet<>();
        findJava().ifPresent(found::add);
        Path bin = Path.of(System.getProperty("java.home", "")).resolve("bin");
        Stream.of("javaw.exe", "java.exe", "java").map(bin::resolve).filter(Files::isRegularFile)
                .map(String::valueOf).forEach(found::add);
        return List.copyOf(found);
    }

    private static Optional<String> findJava() {
        try {
            Optional<String> command = ProcessHandle.current().info().command()
                    .filter(path -> Files.isRegularFile(Path.of(path)));
            if (command.isPresent()) {
                return command;
            }
        } catch (RuntimeException e) {
            LOGGER.debug("[Hotwire] the game's own command is not told: {}", e.toString());
        }
        Path bin = Path.of(System.getProperty("java.home", "")).resolve("bin");
        return Stream.of("javaw.exe", "java.exe", "java").map(bin::resolve).filter(Files::isRegularFile)
                .map(String::valueOf).findFirst();
    }

    public static List<String> getUnfinished(UpdateQueue queue) {
        return queue.getEntries().stream().filter(entry -> !entry.reason().isEmpty())
                .map(entry -> entry.name() + " " + entry.toVersion() + " was not put in place: " + entry.reason()
                        + " It is tried again at the next close; cancel it any time from Pending tasks.")
                .toList();
    }

    public static void saveLastLogs(Path swapper, Path logs) {
        if (!Files.isDirectory(swapper)) {
            return;
        }
        StringBuilder all = new StringBuilder();
        try (DirectoryStream<Path> written = Files.newDirectoryStream(swapper, "*.log")) {
            for (Path log : written) {
                String text = Files.readString(log);
                if (!text.isBlank()) {
                    all.append(log.getFileName()).append('\n').append(text).append('\n');
                }
            }
            if (all.isEmpty()) {
                Files.deleteIfExists(logs.resolve(LAST_LOGS));
            } else {
                Files.createDirectories(logs);
                Files.writeString(logs.resolve(LAST_LOGS), all);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] the last close's logs could not be read: {}", e.toString());
        }
    }
}
