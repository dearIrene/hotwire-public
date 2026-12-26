package dev.moon.hotwire.telemetry;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.report.NativeCrash;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class UnclosedGame {
    private static final long SETTLE_MILLIS = 1000;
    static final String ENDED = "ended without closing, ";

    private static volatile long windowMillis = 10 * 60 * 1000;
    private static volatile long lastDone;
    private static final AtomicBoolean WAITING = new AtomicBoolean();

    private static volatile long tickMillis = 10_000;
    private static final AtomicBoolean TICKING = new AtomicBoolean();
    private static volatile @Nullable Path file;
    private static volatile boolean begun;
    private static volatile @Nullable ScheduledExecutorService writer;

    private UnclosedGame() {
    }

    public static void readLastGame(Path kept) {
        try {
            if (!Files.exists(kept)) {
                return;
            }
            String[] read = Files.readString(kept, StandardCharsets.UTF_8).strip().split("\n", 2);
            String event = read[0].strip();
            long pid = read.length > 1 && read[1].strip().matches("\\d{1,18}") ? Long.parseLong(read[1].strip()) : -1;
            Left left = readLeftBehind(kept.toAbsolutePath().getParent().getParent(),
                    Files.getLastModifiedTime(kept).toMillis(), pid, List.of(
                            Path.of("").toAbsolutePath(), Path.of(System.getProperty("java.io.tmpdir"))));

            if (!event.isEmpty() && !isAskedCrash(left)
                    && !(left.how().isEmpty() && (event.contains(ENDED + "after close begun") || isStopped(event)))) {
                String said = ENDED.substring(0, ENDED.length() - 2) + " (" + left.how() + "),";
                AtomicFiles.writeUnforced(findReady(kept),
                        addLines(left.how().isEmpty() ? event : event.replace(ENDED, said), left.lines()));
            }
            Files.delete(kept);
        } catch (IOException | RuntimeException e) {
        }
    }

    private static Path findReady(Path kept) {
        return kept.resolveSibling("unclosed-ready.json");
    }

    public static void start(Path kept, Consumer<String> to) {
        readLastGame(kept);
        try {
            Path ready = findReady(kept);
            if (Files.exists(ready)) {
                String event = Files.readString(ready, StandardCharsets.UTF_8);
                Files.delete(ready);
                to.accept(tidyReportHead(event));
            }
        } catch (IOException | RuntimeException e) {
        }
        file = kept;
        Runtime.getRuntime().addShutdownHook(new Thread(UnclosedGame::close, "hotwire-unclosed-close"));
    }

    static String tidyReportHead(String event) {
        if (!event.contains("(" + WITH_REPORT + ")")) {
            return event;
        }
        JsonObject all = JsonParser.parseString(event).getAsJsonObject();
        JsonObject extra = all.getAsJsonObject("extra");
        if (extra != null && extra.get("left_behind") instanceof JsonArray lines) {
            JsonArray told = new JsonArray();
            for (JsonElement line : lines) {
                String said = line.getAsString();
                told.add(said.startsWith("at ") || GAMES_OWN.contains(said) ? said : Telemetry.tidyLine(said));
            }
            extra.add("left_behind", told);
        }
        return all.toString();
    }

    private static final String WITH_REPORT = "with a crash report";

    private static final Set<String> GAMES_OWN = Stream.of("Render Frame", "Unexpected error", "Rendering overlay",
            "Rendering screen", "Initializing game", "Exception in server tick loop", "Exception ticking world",
            "Ticking entity", "Ticking player", "Ticking block entity", "Ticking screen", "Ticking Particle",
            "Rendering Particle", "Rendering entity in world", "Rendering Block Entity", "Tesselating block in world",
            "Tesselating block model", "Batching sections", "Building chunk", "Watching Server")
            .map(what -> "Description: " + what).collect(Collectors.toSet());

    record Left(String how, List<String> lines) {
    }

    static boolean isStopped(String event) {
        if (!event.contains("\"underway\":[]") || event.contains("\"exception\":{")) {
            return false;
        }
        Matcher seconds = SECONDS.matcher(event);
        return (seconds.find() && Long.parseLong(seconds.group(1)) >= STOPPED_AFTER) || REFUSED.matcher(event).find();
    }

    private static final long STOPPED_AFTER = 10;
    private static final Pattern SECONDS = Pattern.compile("\"seconds\":(\\d{1,9})");
    private static final Pattern REFUSED = Pattern.compile(ENDED + "after \\S+ Refused");

    static boolean isAskedCrash(Left left) {
        return !left.lines().isEmpty() && left.lines().get(0).contains("Manually triggered debug crash");
    }

    static String findLeftBehind(Path gameDir, long since) {
        return readLeftBehind(gameDir, since, -1, List.of()).how();
    }

    static Left readLeftBehind(Path gameDir, long since, long pid, List<Path> elsewhere) {
        String nativeIn = null;
        List<String> lines = List.of();
        try (Stream<Path> files = Files.list(gameDir)) {
            for (Path one : (Iterable<Path>) Stream.concat(files,
                    elsewhere.stream().map(folder -> folder.resolve("hs_err_pid" + pid + ".log")))::iterator) {
                String name = one.getFileName().toString();
                if (name.startsWith("hs_err_pid") && name.endsWith(".log") && isNewer(one, since)) {
                    List<String> read = Files.readAllLines(one, StandardCharsets.ISO_8859_1);
                    nativeIn = findProblematicLibrary(read);
                    lines = new ArrayList<>(readNativeDeath(read));
                    lines.add(describeChange(NativeCrash.read(String.join("\n", read))));
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        if (nativeIn != null) {
            return new Left("native crash in " + nativeIn, lines);
        }
        try (Stream<Path> files = Files.list(gameDir.resolve("crash-reports"))) {
            Path report = files.filter(one -> one.getFileName().toString().startsWith("crash-")
                    && isNewer(one, since)).findFirst().orElse(null);
            if (report != null) {
                return new Left(WITH_REPORT, readReportHead(Files.readAllLines(report,
                        StandardCharsets.UTF_8)));
            }
        } catch (IOException | RuntimeException e) {
        }
        return new Left("", List.of());
    }

    static String describeChange(NativeCrash crash) {
        return "redefining " + crash.redefining() + ", " + (crash.sinceChange().isPresent()
                ? String.format(Locale.ROOT, "%.1f s after the last redefined class",
                        crash.sinceChange().getAsDouble())
                : "no redefined class among the JVM's last records");
    }

    private static final int FRAMES = 14;
    private static final int LONGEST = 200;

    static List<String> readNativeDeath(List<String> file) {
        List<String> out = new ArrayList<>();
        for (int at = 0; at < file.size(); at++) {
            String line = file.get(at);
            if (line.startsWith("# Native memory allocation")) {
                keep(out, line);
            } else if (line.startsWith("#  ") && out.isEmpty()) {
                int pc = line.indexOf(" at pc=");
                keep(out, pc < 0 ? line : line.substring(0, pc));
            } else if (line.startsWith("# Problematic frame:") && at + 1 < file.size()) {
                keep(out, file.get(at + 1));
            } else if (line.startsWith("Current CompileTask:") && at + 1 < file.size()) {
                keep(out, line);
                keep(out, file.get(at + 1));
            } else if (line.startsWith("Current thread") || line.startsWith("VM_Operation")) {
                keep(out, line.replaceAll("\\(0x[0-9a-fA-F]+\\)", "").replaceAll(", stack\\(.*", "]"));
            } else if (line.startsWith("siginfo:")) {
                keep(out, describeAddress(line));
            } else if (line.startsWith("Native frames:") || line.startsWith("Java frames:")) {
                keep(out, line.substring(0, line.indexOf(':') + 1));
                for (int frame = at + 1; frame < file.size() && frame <= at + FRAMES
                        && !file.get(frame).isBlank(); frame++) {
                    keep(out, file.get(frame));
                }
            } else if (line.startsWith("Time:") && line.contains("elapsed time:")) {
                keep(out, line.substring(line.indexOf("elapsed time:")).replaceAll(" \\(.*", ""));
            } else if (line.startsWith("---------------  P R O C E S S")) {
                break;
            }
        }
        return out;
    }

    private static String describeAddress(String line) {
        Matcher address = Pattern.compile("(?:address|si_addr:) 0x([0-9a-fA-F]+)")
                .matcher(line);
        if (!address.find()) {
            return "siginfo: no address";
        }
        String how = line.contains("reading") ? "reading" : line.contains("writing") ? "writing" : "at";
        boolean nearNull = Long.compareUnsigned(Long.parseUnsignedLong(address.group(1), 16), 0x10000) < 0;
        return "siginfo: " + how + (nearNull ? " near null" : " an address");
    }

    static List<String> readReportHead(List<String> file) {
        List<String> out = new ArrayList<>();
        for (int at = 0; at < file.size(); at++) {
            if (!file.get(at).startsWith("Description:")) {
                continue;
            }
            keep(out, file.get(at));
            for (int line = at + 1; line < file.size() && out.size() <= FRAMES + 1; line++) {
                if (file.get(line).isBlank() && out.size() > 1) {
                    break;
                }
                keep(out, file.get(line));
            }
            break;
        }
        return out;
    }

    private static void keep(List<String> out, String line) {
        String plain = line.replaceAll("\\[[^\\]]*[\\\\/]([^\\\\/\\]]+)\\]", "[$1]").strip();
        if (plain.isEmpty() || plain.contains(":\\") || plain.contains("/home/") || plain.contains("/Users/")) {
            return;
        }
        out.add(plain.length() > LONGEST ? plain.substring(0, LONGEST) : plain);
    }

    static String addLines(String event, List<String> lines) {
        String before = ",\"underway\":";
        int at = event.indexOf(before);
        if (lines.isEmpty() || at < 0) {
            return event;
        }
        StringBuilder list = new StringBuilder(",\"left_behind\":");
        Telemetry.writeList(list, lines);
        return event.substring(0, at) + list + event.substring(at);
    }

    private static boolean isNewer(Path file, long since) {
        try {
            return Files.getLastModifiedTime(file).toMillis() >= since;
        } catch (IOException e) {
            return false;
        }
    }

    static String findProblematicLibrary(List<String> lines) {
        for (int at = 0; at + 1 < lines.size(); at++) {
            if (lines.get(at).startsWith("# Problematic frame:")) {
                String frame = lines.get(at + 1);
                int open = frame.indexOf('[');
                if (open < 0) {
                    return frame.startsWith("# J") ? "compiled Java code" : "unknown code";
                }
                String inside = frame.substring(open + 1);
                int end = inside.length();
                for (char stop : new char[] {'+', ']', ' '}) {
                    int found = inside.indexOf(stop);
                    if (found >= 0 && found < end) {
                        end = found;
                    }
                }
                String library = inside.substring(0, end);
                return library.substring(Math.max(library.lastIndexOf('/'), library.lastIndexOf('\\')) + 1);
            }
        }

        return lines.stream().anyMatch(line -> line.startsWith("# There is insufficient memory"))
                ? "the JVM, with no system memory left" : "unknown code";
    }

    static void begin() {
        begun = true;
        lastDone = System.nanoTime();
        touch();
        ScheduledExecutorService now = writer;
        if (now != null) {
            ScheduledFuture<?> unused = now.schedule(UnclosedGame::expire, windowMillis, TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized void expire() {
        if (!begun || System.nanoTime() - lastDone < TimeUnit.MILLISECONDS.toNanos(windowMillis)) {
            return;
        }
        begun = false;
        Path kept = file;
        try {
            if (kept != null) {
                AtomicFiles.deleteIfExists(kept);
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    public static boolean isKept() {
        return begun;
    }

    public static void writeNow() {
        write();
    }

    static void setWindowForTest(long millis) {
        windowMillis = millis;
    }

    static void setTickForTest(long millis) {
        tickMillis = millis;
        TICKING.set(false);
    }

    static void touch() {
        if (!begun || file == null || !WAITING.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService now = writer;
        if (now == null) {
            synchronized (UnclosedGame.class) {
                now = writer;
                if (now == null) {
                    ScheduledThreadPoolExecutor made = new ScheduledThreadPoolExecutor(1, work -> {
                        Thread thread = new Thread(work, "hotwire-unclosed");
                        thread.setDaemon(true);
                        return thread;
                    });
                    writer = made;
                    now = made;
                }
            }
        }

        ScheduledFuture<?> unused = now.schedule(UnclosedGame::write, SETTLE_MILLIS, TimeUnit.MILLISECONDS);
    }

    static void writeAfter(long millis) {
        ScheduledExecutorService now = writer;
        if (now != null && begun) {
            ScheduledFuture<?> unused = now.schedule(UnclosedGame::write, millis, TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized void write() {
        WAITING.set(false);
        if (!begun) {
            return;
        }
        Path kept = file;
        String event = Telemetry.writeUnclosed();
        if (kept == null) {
            return;
        }
        try {
            if (event == null) {
                AtomicFiles.deleteIfExists(kept);
                return;
            }

            AtomicFiles.writeUnforced(kept, event + "\n" + ProcessHandle.current().pid());
            tick();
        } catch (IOException | RuntimeException e) {
        }
    }

    private static void tick() {
        ScheduledExecutorService now = writer;
        if (now != null && TICKING.compareAndSet(false, true)) {
            ScheduledFuture<?> unused = now.schedule(() -> {
                TICKING.set(false);
                write();
            }, tickMillis, TimeUnit.MILLISECONDS);
        }
    }

    static synchronized void close() {
        begun = false;
        Path kept = file;
        file = null;
        try {
            if (kept != null) {
                AtomicFiles.deleteIfExists(kept);
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    static void reset() {
        begun = false;
        file = null;
        WAITING.set(false);
    }
}
