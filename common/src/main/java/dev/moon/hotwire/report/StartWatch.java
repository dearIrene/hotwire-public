package dev.moon.hotwire.report;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.ui.pages.SettingsPage;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StartWatch {
    private static final Logger LOGGER = LoggerFactory.getLogger(StartWatch.class);

    private static final int SHOW = 1;
    private static final int CLOSE = 0;
    private static final int DISCORD = 2;

    private static final int SHOW_AND_DISCORD = 3;
    private static final long WAIT_MS = Flags.START_WATCH_MILLIS;
    private static final int MOST_FILE_BYTES = 16 << 20;
    private static final int CRASHES = 3;
    private static final Set<String> NOT_MODS = Set.of("minecraft", "java", "fabricloader", "mixinextras");
    private static volatile Instant began = Instant.EPOCH;
    private static volatile boolean reached;
    private static volatile boolean written;

    private static volatile boolean stopped;

    private static volatile @Nullable Path quiet;

    public interface FailedStart {
        boolean offer(String why, String evidence, boolean closing);
    }

    private static volatile FailedStart failedStart = (why, evidence, closing) -> false;
    private static volatile Runnable onReached = () -> { };
    private static volatile @Nullable Path gameFolder;

    private StartWatch() {
    }

    public static void listen(FailedStart failed, Runnable reachedMenu) {
        failedStart = failed;
        onReached = reachedMenu;
    }

    public static void begin(Path game, BooleanSupplier loaded) {
        began = Instant.now();
        gameFolder = game;
        Thread wait = new Thread(() -> {
            long until = System.nanoTime() + WAIT_MS * 1_000_000L;
            try {
                while (!reached && System.nanoTime() < until) {
                    Thread.sleep(1_000);

                    if (isLoaded(loaded)) {
                        reachMenu();
                    }
                }
            } catch (InterruptedException e) {
                return;
            }
            if (reached) {
                return;
            }
            String why = "The game had not reached its menu " + WAIT_MS / 1000 + " s after it started";
            quiet = write(game, why, true);
            if (reached) {
                reachMenu();
                return;
            }
            long shown = System.nanoTime() + 3 * WAIT_MS * 1_000_000L;
            try {
                while (!reached && System.nanoTime() < shown) {
                    Thread.sleep(1_000);
                    if (isLoaded(loaded)) {
                        reachMenu();
                    }
                }
            } catch (InterruptedException e) {
                return;
            }
            Path zip = quiet;
            if (!reached && zip != null) {
                showWhere(zip, why, false);
            }
        }, "hotwire-start-watch");
        wait.setDaemon(true);
        wait.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Close close = onClose(reached, stopped, quiet != null);
            if (close == Close.NOTHING) {
                return;
            }

            FreezeDump.stop();
            String why = "The game closed before it reached its menu";
            Path zip = quiet != null ? quiet : write(game, why, false);
            if (zip == null) {
                return;
            }
            if (close == Close.OFFER) {
                Path folder = gameFolder;
                if (folder != null) {
                    failedStart.offer(why, findEvidence(folder), true);
                }
            } else {
                showWhere(zip, why, true);
            }
        }, "hotwire-start-close"));
    }

    enum Close { NOTHING, OFFER, WINDOW }

    static Close onClose(boolean reached, boolean stopped, boolean slow) {
        if (reached || (stopped && !slow)) {
            return Close.NOTHING;
        }
        return stopped ? Close.OFFER : Close.WINDOW;
    }

    private static boolean isLoaded(BooleanSupplier loaded) {
        try {
            return loaded.getAsBoolean();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static boolean isReached() {
        return reached || began.equals(Instant.EPOCH);
    }

    public static void noteStop() {
        stopped = true;
    }

    public static void reachMenu() {
        if (!reached) {
            Runnable told = onReached;
            onReached = () -> { };
            Thread tell = new Thread(told, "hotwire-start-reached");
            tell.setDaemon(true);
            tell.start();
        }
        reached = true;
        Path zip = quiet;
        quiet = null;
        if (zip != null) {
            try {
                Files.deleteIfExists(zip);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] the start report of a slow start could not be removed", e);
            }
        }
    }

    private static synchronized @Nullable Path write(Path game, String why, boolean slow) {
        if (written) {
            return null;
        }
        written = true;
        Set<String> personal = findPersonal();
        String stamp = LocalDateTime.now(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT));
        Path zip = game.resolve("hotwire").resolve("reports").resolve("Hotwire start report " + stamp + ".zip");
        try {
            Files.createDirectories(zip.getParent());
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
                put(out, "diagnostic.txt", describe(game, why, slow), personal);
                putFile(out, "logs/latest.log", game.resolve("logs").resolve("latest.log"), personal);
                putFile(out, "logs/debug.log", game.resolve("logs").resolve("debug.log"), personal);
                for (Path file : list(game.resolve("hotwire").resolve("logs"))) {
                    if (!file.getFileName().toString().equals(HotwireLog.STARTUP)
                            || findModified(file).isAfter(began)) {
                        putFile(out, "hotwire/logs/" + file.getFileName(), file, personal);
                    }
                }
                putFile(out, "hotwire/last-freeze.txt", game.resolve("hotwire").resolve("last-freeze.txt"), personal);
                List<Path> crashes = new ArrayList<>(list(game.resolve("crash-reports")));
                crashes.sort(Comparator.comparing(StartWatch::findModified).reversed());
                for (Path crash : crashes.subList(0, Math.min(CRASHES, crashes.size()))) {
                    putFile(out, "crash-reports/" + crash.getFileName(), crash, personal);
                }
                for (Path file : list(game)) {
                    if (file.getFileName().toString().startsWith("hs_err")) {
                        putFile(out, file.getFileName().toString(), file, personal);
                    }
                }
            }
            if (slow) {
                LOGGER.info("[Hotwire] {}; a report is kept ready in case it never does", why);
            } else {
                String cause = describeCause(game);
                LOGGER.error("[Hotwire] {}: everything that says why is in {}{}", why, zip,
                        cause == null ? "" : "\n" + cause);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[Hotwire] {}, and the start report could not be written", why, e);
            return null;
        }
        return zip;
    }

    private static String describe(Path game, String why, boolean slow) {
        StringBuilder out = new StringBuilder();
        out.append("Hotwire start report\n").append(why).append(", at ").append(Instant.now()).append('\n');
        out.append("Started ").append(began).append("\n\n");
        String cause = slow ? null : describeCause(game);
        if (cause != null) {
            out.append(cause).append("\n\n");
        }
        for (String key : List.of("java.version", "java.vendor", "java.vm.name", "os.name", "os.version", "os.arch")) {
            out.append(key).append(": ").append(System.getProperty(key)).append('\n');
        }
        Runtime runtime = Runtime.getRuntime();
        out.append("memory: ").append(runtime.maxMemory() >> 20).append(" MB at most, ")
                .append(runtime.availableProcessors()).append(" processors\n");
        out.append("JVM switches: ").append(String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()))
                .append("\n\nMods folder:\n");
        for (Path mod : list(game.resolve("mods"))) {
            out.append("  ").append(mod.getFileName()).append("  ").append(findSize(mod)).append('\n');
        }
        out.append("\nThreads:\n");

        for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, !slow)) {
            out.append('"').append(thread.getThreadName()).append("\" ").append(thread.getThreadState()).append('\n');
            for (StackTraceElement frame : thread.getStackTrace()) {
                out.append("    at ").append(frame).append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static Set<String> findPersonal() {
        Set<String> personal = new HashSet<>();
        List<String> words = List.of(System.getProperty("sun.java.command", "").split(" ", -1));
        int at = words.indexOf("--username");
        if (at >= 0 && at + 1 < words.size()) {
            personal.add(words.get(at + 1));
        }
        String user = System.getProperty("user.name");
        if (user != null) {
            personal.add(user);
        }
        return personal;
    }

    private static void putFile(ZipOutputStream out, String name, Path file, Set<String> personal) throws IOException {
        if (!Files.isRegularFile(file)) {
            return;
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file)) {
            bytes = in.readNBytes(MOST_FILE_BYTES);
        }
        put(out, name, new String(bytes, StandardCharsets.UTF_8), personal);
    }

    private static void put(ZipOutputStream out, String name, String text, Set<String> personal) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(ReportBundle.redact(text, personal).getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    private static List<Path> list(Path folder) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static Instant findModified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toInstant();
        } catch (IOException e) {
            return Instant.EPOCH;
        }
    }

    private static String findSize(Path file) {
        try {
            return Files.size(file) / 1024 + " KB";
        } catch (IOException e) {
            return "?";
        }
    }

    private static void showWhere(Path zip, String why, boolean closing) {
        Path game = gameFolder;
        try {
            String evidence = game == null ? "" : findEvidence(game);
            if (game != null && failedStart.offer(why, evidence, closing)) {
                return;
            }

            int answerAt = evidence.indexOf("Hotwire involved?");
            if (answerAt >= 0 && CrashBlame.answerOf(evidence.substring(answerAt, Math.max(answerAt,
                    evidence.indexOf('\n', answerAt)))) == CrashBlame.Answer.NOT_OURS) {
                LOGGER.info("[Hotwire] {}; the crash is not Hotwire's, so it shows no window. Its report: {}", why,
                        zip);
                return;
            }

            StartCause cause = game == null ? null : findCause(game);
            if (cause != null && cause.isOtherMods()) {
                LOGGER.info("[Hotwire] {}: {} stopped it ({}); not Hotwire's, so it shows no window. Its report: {}",
                        why, describeMod(Objects.requireNonNull(cause.findMod())), cause.thrown(), zip);
                return;
            }
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] the failed start's own window could not be shown", e);
        }
        String message = why + ".\n\nSend this file to Hotwire:\n" + zip;

        Thread show = new Thread(() -> {
            Integer pressed = askToShow("Hotwire: the game did not start", message);
            if (pressed == null) {
                showFile(zip, true);
                return;
            }
            while (pressed != null && pressed != CLOSE) {
                if (pressed == SHOW || pressed == SHOW_AND_DISCORD) {
                    showFile(zip, false);
                }
                if (pressed == DISCORD || pressed == SHOW_AND_DISCORD) {
                    openLink(SettingsPage.DISCORD);
                }
                pressed = askToShow("Hotwire: the game did not start", message);
            }
        }, "hotwire-start-box");
        show.setDaemon(!closing);
        show.start();
        if (closing) {
            try {
                show.join(10 * 60_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static @Nullable StartCause findCause(Path game) {
        StringBuilder text = new StringBuilder(read(game.resolve("logs").resolve("latest.log")));
        for (Path crash : list(game.resolve("crash-reports"))) {
            if (findModified(crash).isAfter(began)) {
                text.append('\n').append(read(crash));
            }
        }
        return StartCause.find(text.toString(), StartWatch::findModOf);
    }

    static @Nullable String describeCause(Path game) {
        StartCause cause;
        try {
            cause = findCause(game);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
        if (cause == null) {
            return null;
        }
        StringBuilder said = new StringBuilder("What stopped it: ");
        String mod = cause.mod();
        said.append(mod != null ? describeMod(mod) : cause.named().isEmpty() ? "no mod's code is in the crash"
                : "no mod's code is in the crash; its words name " + String.join(", ", cause.named()));
        said.append("\n  ").append(cause.thrown());
        if (cause.isOtherVersion()) {
            said.append("\n  This Minecraft (").append(findVersion("minecraft")).append(") has no such class or member:"
                    + " the mod is likely made for another version of the game.");
        }
        said.append(cause.hotwire() ? "\nHotwire's own code is in the crash."
                : "\nHotwire's own code is not in the crash.");
        return said.toString();
    }

    private static String describeMod(String id) {
        Optional<ModContainer> found = FabricLoader.getInstance().getModContainer(id);
        if (found.isEmpty()) {
            return id;
        }
        ModContainer mod = found.get();
        String said = mod.getMetadata().getName() + " (" + id + " "
                + mod.getMetadata().getVersion().getFriendlyString();
        try {
            List<Path> paths = mod.getOrigin().getPaths();
            if (!paths.isEmpty() && paths.getFirst().getFileName() != null) {
                said += ", " + paths.getFirst().getFileName();
            }
        } catch (UnsupportedOperationException e) {
        }
        return said + ")";
    }

    private static String findVersion(String id) {
        return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getVersion()
                .getFriendlyString()).orElse("?");
    }

    private static @Nullable String findModOf(String type) {
        String file = type.replace('.', '/') + ".class";
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            String id = mod.getMetadata().getId();
            if (!NOT_MODS.contains(id) && mod.findPath(file).isPresent()) {
                return id;
            }
        }
        return null;
    }

    static String findEvidence(Path game) {
        StringBuilder evidence = new StringBuilder();
        for (Path crash : list(game.resolve("crash-reports"))) {
            if (findModified(crash).isAfter(began)) {
                evidence.append(read(crash)).append('\n');
            }
        }
        String log = read(game.resolve("logs").resolve("latest.log"));
        int error = indexOfFirst(log, "/ERROR]", "/FATAL]");
        if (error >= 0) {
            evidence.append(log, log.lastIndexOf('\n', error) + 1, log.length());
        }
        return evidence.toString();
    }

    private static int indexOfFirst(String text, String... marks) {
        int first = -1;
        for (String mark : marks) {
            int at = text.indexOf(mark);
            if (at >= 0 && (first < 0 || at < first)) {
                first = at;
            }
        }
        return first;
    }

    private static String read(Path file) {
        if (!Files.isRegularFile(file)) {
            return "";
        }
        try (InputStream in = Files.newInputStream(file)) {
            return new String(in.readNBytes(MOST_FILE_BYTES), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void openLink(String link) {
        try {
            new ProcessBuilder(ReportZips.findLinkCommand(link)).start().waitFor(2, TimeUnit.SECONDS);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the link could not be opened: {}", link, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void showFile(Path zip, boolean folderOnly) {
        Path file = zip.toAbsolutePath().normalize();
        Path folder = file.getParent();
        if (folder == null) {
            return;
        }
        try {
            new ProcessBuilder(folderOnly ? ReportZips.findOpenCommand(folder) : ReportZips.findShowCommand(file))
                    .start().waitFor(2, TimeUnit.SECONDS);
        } catch (IOException e) {
            if (!folderOnly) {
                showFile(zip, true);
                return;
            }
            LOGGER.warn("[Hotwire] the reports folder could not be opened", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static @Nullable Integer askToShow(String title, String message) {
        ClassLoader loader = StartWatch.class.getClassLoader();
        try {
            Class<?> tinyfd = Class.forName("org.lwjgl.util.tinyfd.TinyFileDialogs", true, loader);

            for (Method box : tinyfd.getMethods()) {
                Class<?>[] parameters = box.getParameterTypes();
                if (box.getName().equals("tinyfd_messageBox") && parameters.length == 5
                        && parameters[0] == CharSequence.class) {
                    String words = stripQuotes(message + "\n\nShow it in its folder, and open Hotwire's Discord to"
                            + " send it there?");
                    Object yes = box.invoke(null, stripQuotes(title), words, "yesno", "error",
                            parameters[4] == int.class ? (Object) 1 : (Object) true);
                    return Boolean.TRUE.equals(yes) || Integer.valueOf(1).equals(yes) ? SHOW_AND_DISCORD : CLOSE;
                }
            }
            return null;
        } catch (ClassNotFoundException e) {
            return askSdl(title, message, loader);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.warn("[Hotwire] tinyfd could not show the start report's window", e);
            return null;
        }
    }

    static String stripQuotes(String words) {
        String typographic = String.valueOf((char) 0x2019);
        return words.replace("'", typographic).replace(String.valueOf('"'), typographic);
    }

    private static @Nullable Integer askSdl(String title, String message, ClassLoader loader) {
        try {
            Class<?> stackType = Class.forName("org.lwjgl.system.MemoryStack", true, loader);
            Class<?> dataType = Class.forName("org.lwjgl.sdl.SDL_MessageBoxData", true, loader);
            Class<?> buttonType = Class.forName("org.lwjgl.sdl.SDL_MessageBoxButtonData", true, loader);
            Class<?> buttonsType = Class.forName("org.lwjgl.sdl.SDL_MessageBoxButtonData$Buffer", true, loader);
            Method text = stackType.getMethod("UTF8", CharSequence.class);
            try (AutoCloseable stack = (AutoCloseable) stackType.getMethod("stackPush").invoke(null)) {
                Object buttons = buttonType.getMethod("calloc", int.class, stackType).invoke(null, 3, stack);
                Method at = buttonsType.getMethod("get", int.class);
                setButton(buttonType, at.invoke(buttons, 0), 1, SHOW, text.invoke(stack, "Show the file"));
                setButton(buttonType, at.invoke(buttons, 1), 0, DISCORD, text.invoke(stack, "Join Discord"));
                setButton(buttonType, at.invoke(buttons, 2), 2, CLOSE, text.invoke(stack, "Close"));
                Object data = dataType.getMethod("calloc", stackType).invoke(null, stack);
                dataType.getMethod("flags", int.class).invoke(data, 0x10 | 0x80);
                dataType.getMethod("title", ByteBuffer.class).invoke(data, text.invoke(stack, title));
                dataType.getMethod("message", ByteBuffer.class).invoke(data, text.invoke(stack, message));
                dataType.getMethod("buttons", buttonsType).invoke(data, buttons);
                IntBuffer pressed = (IntBuffer) stackType.getMethod("mallocInt", int.class).invoke(stack, 1);
                pressed.put(0, CLOSE);
                Object shown = Class.forName("org.lwjgl.sdl.SDLMessageBox", true, loader)
                        .getMethod("SDL_ShowMessageBox", dataType, IntBuffer.class).invoke(null, data, pressed);
                return Boolean.TRUE.equals(shown) ? pressed.get(0) : null;
            }
        } catch (Exception | LinkageError e) {
            LOGGER.warn("[Hotwire] SDL could not show the start report's window", e);
            return null;
        }
    }

    private static void setButton(Class<?> type, Object button, int keys, int id, Object words)
            throws ReflectiveOperationException {
        type.getMethod("flags", int.class).invoke(button, keys);
        type.getMethod("buttonID", int.class).invoke(button, id);
        type.getMethod("text", ByteBuffer.class).invoke(button, words);
    }
}
