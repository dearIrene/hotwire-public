package dev.moon.hotwire.report;

import dev.moon.hotwire.telemetry.Telemetry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CrashedStarts {
    private static final Logger LOGGER = LoggerFactory.getLogger(CrashedStarts.class);
    static final int CRASHES = 2;
    private static final String MARK = "starting";
    private static final String STATE = "stand-back";
    private static final String SITE = "stand-back-class";

    private static final String EARLY_END = "start-crash";
    private static final long START_CRASH_WITHIN = TimeUnit.MINUTES.toMillis(30);

    enum Mode { NORMAL, TRYING, STANDING }

    record State(Mode mode, int crashed, boolean cleared, boolean retried, String version, String mods) {
        static final State FRESH = new State(Mode.NORMAL, 0, false, false, "", "");
    }

    public enum Told { NOTHING, FOUND, STILL }

    private static @Nullable Path markFile;
    private static @Nullable Path stateFile;
    private static boolean menuSeen;
    private static @Nullable Path earlyEndFile;
    private static boolean watching;
    private static State state = State.FRESH;
    private static boolean decided;
    private static volatile boolean off;
    private static @Nullable Path evidence;
    private static @Nullable Path siteFile;

    private static volatile @Nullable Predicate<String> loaded;

    private static final Pattern UNPATCHED = Pattern.compile("Mixin transformation of (\\S+) failed");
    private static final Pattern LOGGED_ERROR = Pattern.compile("^\\[[^]]*] \\[[^]]*/(?:ERROR|FATAL)]:? ?");
    private static volatile Told told = Told.NOTHING;

    private CrashedStarts() {
    }

    public static synchronized boolean decide(Path game, Path hotwire, Path mods, String version,
            Supplier<Path> cache) {
        if (decided) {
            return off;
        }
        decided = true;
        try {
            String own = findOwnName(game, mods);
            Path mark = hotwire.resolve(MARK + own);
            Path stateAt = hotwire.resolve(STATE + own + ".txt");
            boolean left = Files.exists(mark);
            Path earlyEnd = hotwire.resolve(EARLY_END + own + ".txt");
            Path crash = left ? findCrashAfter(game, earlyEnd, Files.getLastModifiedTime(mark)) : null;
            boolean crashed = crash != null;
            evidence = crash;
            State before = read(stateAt);
            Path siteAt = hotwire.resolve(SITE + own + ".txt");
            String setup = findSetup(mods);
            List<String> site = readSite(siteAt);

            if (site.size() >= 3 && site.get(0).equals("skip") && !site.get(2).equals(setup)) {
                writeSite(siteAt, List.of());
                site = List.of();
            }
            boolean counted = crashed && !isToldNothingOf(site, crash, setup);
            State now = findNext(before, left, counted, version, setup);
            siteFile = siteAt;
            if (now.mode() == Mode.TRYING && before.mode() != Mode.TRYING) {
                String crashedClass = findCrashedClass(crash);
                writeSite(siteAt, crashedClass == null ? List.of() : List.of("trying", crashedClass));

                try {
                    deleteTree(cache.get());
                } catch (IOException | RuntimeException | LinkageError e) {
                    LOGGER.warn("[Hotwire] could not empty the cache: {}", e.toString());
                }
            }
            Files.createDirectories(hotwire);

            Files.writeString(mark, version, StandardCharsets.UTF_8);
            write(stateAt, now);
            markFile = mark;
            stateFile = stateAt;
            earlyEndFile = earlyEnd;
            state = now;
            off = now.mode() != Mode.NORMAL;
            if (now.mode() != before.mode() || now.crashed() != before.crashed()) {
                LOGGER.warn("[Hotwire] the last start {}; {}", crashed ? "crashed before the menu" : "ended before"
                        + " the menu without a crash", describe(now));
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] could not read or keep how the last starts went; this one starts as ever", e);
            markFile = null;
            stateFile = null;
            off = false;
        }
        return off;
    }

    public static boolean isOff() {
        return off;
    }

    public static synchronized boolean isRetried() {
        return state.retried();
    }

    public static void setLoadedCheck(Predicate<String> isLoaded) {
        loaded = isLoaded;
    }

    static @Nullable String findCrashedClass(@Nullable Path crash) {
        if (crash == null) {
            return null;
        }
        try (Stream<String> lines = Files.lines(crash, StandardCharsets.ISO_8859_1)) {
            String found = null;
            for (String line : lines.limit(400).toList()) {
                if (line.startsWith("\tat ") && (line.contains("dev.moon.hotwire") || line.contains("$hotwire$"))) {
                    return null;
                }
                Matcher named = found == null ? UNPATCHED.matcher(line) : null;
                if (named != null && named.find()) {
                    found = named.group(1);
                }
            }
            return found;
        } catch (IOException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static List<String> readSite(@Nullable Path at) {
        try {
            return at != null && Files.exists(at) ? Files.readAllLines(at, StandardCharsets.UTF_8) : List.of();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static void writeSite(@Nullable Path at, List<String> lines) {
        if (at == null) {
            return;
        }
        try {
            if (lines.isEmpty()) {
                Files.deleteIfExists(at);
            } else {
                Files.write(at, lines, StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] could not note which class the crashed starts could not load: {}", e.toString());
        }
    }

    static boolean isToldNothingOf(List<String> site, @Nullable Path crash, String setup) {
        return site.size() >= 3 && site.get(0).equals("skip") && site.get(2).equals(setup)
                && site.get(1).equals(findCrashedClass(crash));
    }

    public static synchronized Told reachMenu() {
        Path mark = markFile;
        Path at = stateFile;
        if (mark == null || at == null || menuSeen) {
            return Told.NOTHING;
        }
        menuSeen = true;
        State before = state;
        List<String> site = readSite(siteFile);
        Predicate<String> isLoaded = loaded;
        String unreached = before.mode() == Mode.TRYING && isLoaded != null && site.size() >= 2
                && site.get(0).equals("trying") && !isLoaded.test(site.get(1)) ? site.get(1) : null;
        if (before.mode() == Mode.TRYING) {
            writeSite(siteFile, unreached == null ? List.of() : List.of("skip", unreached, before.mods()));
        }
        if (unreached != null) {
            LOGGER.warn("[Hotwire] this start without Hotwire never loaded {}, the class whose patch crashed the"
                    + " starts before it: it tells nothing of whose those were, and Hotwire is on at the next",
                    unreached);
        }
        State now = switch (before.mode()) {
            case TRYING -> unreached != null ? new State(Mode.NORMAL, 0, false, before.retried(), "", before.mods())
                    : new State(Mode.STANDING, 0, false, before.retried(), before.version(), before.mods());
            case STANDING -> before;
            case NORMAL -> new State(Mode.NORMAL, 0, false, before.retried(), before.version(), before.mods());
        };
        try {
            write(at, now);
            Files.deleteIfExists(mark);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] could not note that the start reached the menu", e);
        }
        state = now;
        Told said = switch (before.mode()) {
            case TRYING -> unreached != null ? Told.NOTHING : Told.FOUND;
            case STANDING -> Told.STILL;
            case NORMAL -> Told.NOTHING;
        };
        told = said;
        return said;
    }

    public static Told getTold() {
        return told;
    }

    public static synchronized void turnBackOn() {
        State now = new State(Mode.NORMAL, 0, false, true, "", "");
        Path at = stateFile;
        if (at == null) {
            return;
        }
        try {
            write(at, now);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] could not turn Hotwire back on for the next start", e);
        }
        state = now;
    }

    static State findNext(State before, boolean left, boolean crashed, String version, String mods) {
        boolean same = mods.equals(before.mods());
        return switch (before.mode()) {
            case STANDING -> {
                if (left && crashed && same) {
                    yield new State(Mode.NORMAL, 0, false, before.retried(), "", mods);
                }
                yield version.equals(before.version()) ? before : new State(Mode.NORMAL, 0, false, false, "", mods);
            }

            case TRYING -> {
                if (left && crashed) {
                    yield new State(Mode.NORMAL, 0, true, before.retried(), "", mods);
                }
                yield same ? before : new State(Mode.NORMAL, before.crashed(), false, before.retried(), "", mods);
            }
            case NORMAL -> {
                if (!left || !crashed || before.cleared()) {
                    yield new State(Mode.NORMAL, before.crashed(), before.cleared(), before.retried(),
                            before.version(), mods);
                }
                int count = before.crashed() + 1;
                yield count >= CRASHES && same ? new State(Mode.TRYING, count, false, before.retried(), version, mods)
                        : new State(Mode.NORMAL, count, false, before.retried(), before.version(), mods);
            }
        };
    }

    static String findSetup(Path mods) {
        List<String> jars = new ArrayList<>();
        if (Files.isDirectory(mods)) {
            try (DirectoryStream<Path> all = Files.newDirectoryStream(mods, "*.jar")) {
                for (Path jar : all) {
                    jars.add(jar.getFileName() + ":" + describeSize(jar));
                }
            } catch (IOException | RuntimeException e) {
                jars.add("the folder could not be read: " + e.getClass().getName());
            }
        }
        Collections.sort(jars);
        jars.add(System.getProperty("java.version") + ":" + Runtime.getRuntime().maxMemory());
        return Integer.toHexString(String.join("/", jars).hashCode());
    }

    private static String describeSize(Path jar) {
        try {
            return String.valueOf(Files.size(jar));
        } catch (IOException | RuntimeException e) {
            return "unreadable";
        }
    }

    static String findOwnName(Path game, Path mods) {
        Path own = mods.toAbsolutePath().normalize();
        return own.equals(game.resolve("mods").toAbsolutePath().normalize()) ? ""
                : "-" + Integer.toHexString(own.toString().hashCode());
    }

    static @Nullable Path findCrashAfter(Path game, Path earlyEnd, FileTime mark) throws IOException {
        Path report = findAnyAfter(game.resolve("crash-reports"), "crash-", mark);
        if (report == null) {
            report = findAnyAfter(game, "hs_err", mark);
        }
        if (report == null && earlyEnd.getParent() != null) {
            report = findAnyAfter(earlyEnd.getParent(), String.valueOf(earlyEnd.getFileName()), mark);
        }
        return report;
    }

    public static synchronized void watchEarlyEnd(Predicate<StackTraceElement> errorPath) {
        Path note = earlyEndFile;
        if (note == null || watching) {
            return;
        }
        watching = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> writeEarlyEnd(note, errorPath),
                "Hotwire start end watch"));
    }

    private static void writeEarlyEnd(Path note, Predicate<StackTraceElement> errorPath) {
        synchronized (CrashedStarts.class) {
            if (menuSeen || markFile == null) {
                return;
            }
        }
        try {
            for (StackTraceElement[] frames : Thread.getAllStackTraces().values()) {
                for (StackTraceElement frame : frames) {
                    if (errorPath.test(frame)) {
                        Files.writeString(note, "Description: the loader ended the start on an error before the"
                                + " game's window (" + frame.getMethodName() + "); its log says which mod\n"
                                + findLastError(note.resolve("../../logs/latest.log").normalize()),
                                StandardCharsets.UTF_8);
                        return;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
        }
    }

    static String findLastError(Path log) {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.ISO_8859_1);
            for (int at = lines.size() - 1; at >= 0; at--) {
                Matcher error = LOGGED_ERROR.matcher(lines.get(at));
                if (error.find()) {
                    return lines.get(at).substring(error.end()) + "\n"
                            + String.join("\n", lines.subList(at + 1, Math.min(lines.size(), at + 300))) + "\n";
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        return "";
    }

    private static @Nullable Path findAnyAfter(Path in, String prefix, FileTime mark) throws IOException {
        if (!Files.isDirectory(in)) {
            return null;
        }
        long from = mark.toMillis();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(in, prefix + "*")) {
            for (Path file : files) {
                long at = Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
                if (at > from && at - from < START_CRASH_WITHIN) {
                    return file;
                }
            }
        }
        return null;
    }

    public static synchronized List<Object> describeCrash() {
        Path crash = evidence;
        if (crash == null) {
            return List.of("", "", "");
        }
        String name = String.valueOf(crash.getFileName());
        List<String> words = new ArrayList<>(List.of(name));
        List<String> causes = new ArrayList<>();
        List<String> frames = new ArrayList<>();
        boolean isNative = false;
        try (Stream<String> lines = Files.lines(crash, StandardCharsets.ISO_8859_1)) {
            List<String> all = lines.limit(400).toList();
            for (int at = 0; at < all.size(); at++) {
                String line = all.get(at);
                if (line.startsWith("# Problematic frame:") && at + 1 < all.size()) {
                    isNative = true;
                    frames.add(all.get(at + 1).strip());
                    break;
                }
                if (line.startsWith("Description:")) {
                    for (String one : all.subList(at, Math.min(all.size(), at + 8))) {
                        if (!one.isBlank()) {
                            (one.startsWith("\tat ") ? frames : words).add(one.strip());
                        }
                    }
                    all.subList(at + 1, all.size()).stream().filter(one -> one.startsWith("Caused by:"))
                            .forEach(one -> causes.addFirst(one.strip()));
                    break;
                }
            }
        } catch (IOException | UncheckedIOException e) {
            words.add("(unreadable)");
        }
        String where = String.join("\n", frames);
        return List.of(String.join("\n", words), String.join("\n", causes),
                isNative ? new Telemetry.Plain(where) : where);
    }

    static State read(Path file) {
        try {
            if (!Files.exists(file)) {
                return State.FRESH;
            }
            String[] parts = Files.readString(file, StandardCharsets.UTF_8).strip().split(" ", 6);
            return new State(Mode.valueOf(parts[0].toUpperCase(Locale.ROOT)), Integer.parseInt(parts[1]),
                    Boolean.parseBoolean(parts[2]), Boolean.parseBoolean(parts[3]), parts.length > 5 ? parts[5] : "",
                    parts.length > 4 ? parts[4] : "");
        } catch (IOException | RuntimeException e) {
            return State.FRESH;
        }
    }

    private static void write(Path file, State now) throws IOException {
        Files.writeString(file, String.join(" ", now.mode().name().toLowerCase(Locale.ROOT),
                String.valueOf(now.crashed()), String.valueOf(now.cleared()), String.valueOf(now.retried()), now.mods(),
                now.version()), StandardCharsets.UTF_8);
    }

    private static String describe(State now) {
        return switch (now.mode()) {
            case TRYING -> "after " + now.crashed() + " such starts, this one runs with Hotwire off to see if it is"
                    + " the cause";
            case STANDING -> "Hotwire stays off";
            case NORMAL -> now.cleared() ? "the start with Hotwire off crashed as well, so Hotwire is not the cause"
                    : now.crashed() + " in a row";
        };
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> all = Files.walk(root)) {
            List<Path> deepestFirst = all.sorted(Comparator.reverseOrder()).toList();
            for (Path one : deepestFirst) {
                Files.deleteIfExists(one);
            }
        }
    }

    static synchronized void resetForTest() {
        markFile = null;
        stateFile = null;
        menuSeen = false;
        state = State.FRESH;
        decided = false;
        off = false;
        evidence = null;
        siteFile = null;
        loaded = null;
        told = Told.NOTHING;
        earlyEndFile = null;
        watching = false;
    }
}
