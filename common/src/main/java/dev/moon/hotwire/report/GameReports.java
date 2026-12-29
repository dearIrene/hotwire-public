package dev.moon.hotwire.report;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.config.AtomicFiles;
import dev.moon.hotwire.engine.LoadedMods;
import dev.moon.hotwire.engine.WorldContentRecord;
import dev.moon.hotwire.plan.SwitchPlan;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.MissingMember;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.store.OutdatedNotice;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.switching.SwitchApplier;
import dev.moon.hotwire.update.ModUpdater;
import dev.moon.hotwire.update.SwapAtClose;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class GameReports {
    private static final int WORLD_LOG_LINES = 3000;
    private static final DateTimeFormatter SPAN = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Logger LOGGER = LoggerFactory.getLogger(GameReports.class);

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private static final int MOST_READ = 8 * 1024 * 1024;

    private static final int NEAR_FRAMES = 12;
    private static volatile @Nullable GameReports current;

    private final Path folder;
    private final Report.Machine machine;
    private final Function<String, String> nameOf;
    private final ReportDetails details;

    private final Set<String> added = new CopyOnWriteArraySet<>();

    private final List<String> story = new CopyOnWriteArrayList<>();
    private final Map<String, String> rebuiltBy = new ConcurrentHashMap<>();

    private final Map<String, LastRebuild> lastRebuilt = new ConcurrentHashMap<>();

    public record LastRebuild(List<String> ids, long at) {
    }
    private final Set<String> redefined = new ConcurrentSkipListSet<>();
    private volatile Set<String> off = Set.of();

    private final Set<String> emptied = ConcurrentHashMap.newKeySet();
    private volatile @Nullable Report last;

    private volatile @Nullable String underWay;

    private volatile boolean fullBefore;

    private static volatile @Nullable String crashOffUnderWay;

    private volatile LocalTime begun = LocalTime.MIN;
    private final Map<String, String> ranWhen = new ConcurrentHashMap<>();

    private volatile @Nullable LastThrow lastThrow;

    private volatile @Nullable Instant lastSessionStart;

    private volatile String lastDecision = "";

    private record LastThrow(List<String> messages, List<String> frames, List<String> mods, List<String> spans) {
    }

    private final AtomicInteger depth = new AtomicInteger();
    private final List<Report.Failure> outerFaults = new CopyOnWriteArrayList<>();

    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("hotwire-reports").daemon().factory());
    private final Instant began = Instant.now();

    public GameReports(Function<String, String> nameOf, ReportDetails details) {
        this.details = details;
        FabricLoader loader = FabricLoader.getInstance();
        this.folder = loader.getGameDir().resolve("hotwire").resolve("reports");
        this.nameOf = nameOf;
        this.machine = new Report.Machine(LoadedMods.findVersion(GameNames.HOTWIRE, "unknown"),
                LoadedMods.findVersion("minecraft", "unknown"), LoadedMods.findVersion("fabricloader", "unknown"),
                details.getMixinVersion(), Runtime.version().toString(),
                System.getProperty("os.name", "") + " " + System.getProperty("os.version", ""),
                "launcher agent", Map.of());
        current = this;
        ActionJournal.get().flushWith(this.writer);
    }

    private static volatile Consumer<Path> crashSaved = file -> { };

    public static void listenForCrashes(Consumer<Path> listener) {
        crashSaved = listener;
    }

    private static final long REPEAT_NANOS = 60_000_000_000L;
    private static String lastCrash = "";
    private static long lastCrashAt;
    private static int repeats;

    public static synchronized boolean countRepeat(Throwable crash, boolean cleared) {
        String what = describeThrow(crash) + (cleared ? " (cleared)" : "");
        long now = System.nanoTime();
        if (what.equals(lastCrash) && now - lastCrashAt < REPEAT_NANOS) {
            repeats++;
            LOGGER.info("[Hotwire] the same crash again ({} since its report): {}", repeats, what);
            return true;
        }
        lastCrash = what;
        lastCrashAt = now;
        repeats = 0;
        return false;
    }

    public static void tellCrashSaved(Path file) {
        crashSaved.accept(file);
    }

    private static String describeThrow(Throwable crash) {
        String message = String.valueOf(crash.getMessage());
        int end = message.indexOf('\n');
        return crash.getClass().getName() + ": " + (end < 0 ? message : message.substring(0, end));
    }

    void markReported(Path crash) {
        Path list = FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("reported-crashes.txt");
        try {
            Files.createDirectories(list.getParent());
            Files.writeString(list, crash.getFileName() + System.lineSeparator(), StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] could not keep the name of the reported crash", e);
        }
    }

    private static Set<String> readReported(Path game) {
        try {
            return Set.copyOf(Files.readAllLines(game.resolve("hotwire").resolve("reported-crashes.txt")));
        } catch (IOException e) {
            return Set.of();
        }
    }

    public static CrashSection getCrashSection() {
        GameReports reports = current;
        if (reports == null) {
            return CrashSection.of(List.of(), List.of(), List.of(), List.of(), null, id -> id);
        }
        List<String> story = new ArrayList<>(reports.story);
        String now = reports.underWay;
        if (now != null) {
            story.add(now);
        }
        return CrashSection.of(reports.off, reports.added, List.of(), reports.redefined, reports.last, reports.nameOf,
                story);
    }

    public void onBegun(Report.Operation operation, String what) {
        List<Report.Failure> before = SwitchFaults.take();
        if (this.depth.getAndIncrement() > 0) {
            this.outerFaults.addAll(before);
            return;
        }
        this.outerFaults.clear();
        this.fullBefore = isHeapNearlyFull();
        this.begun = LocalTime.now(ZoneId.systemDefault()).withNano(0);
        this.underWay = this.begun + " " + operation.getWords() + " " + what
                + ": under way, the classes it redefined so far not counted below";
    }

    public static boolean isHeapNearlyFull() {
        long left = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage after = pool.getType() == MemoryType.HEAP ? pool.getCollectionUsage() : null;
            if (after != null) {
                left += after.getUsed();
            }
        }
        return left > Runtime.getRuntime().maxMemory() / 10 * 9;
    }

    public static void setCrashOffUnderWay(@Nullable String mod) {
        crashOffUnderWay = mod;
    }

    public void onEnded() {
        if (this.depth.decrementAndGet() <= 0) {
            this.depth.set(0);
            this.underWay = null;
        }
    }

    static final String TIED_LINE = "[Hotwire] the game crashed after a change of Hotwire's. {}: {}";

    public static void logCrashDecision(CrashSection.Detail trace, Throwable crash) {
        if (CrashBlame.answerOf(trace.value()) == CrashBlame.Answer.TIED) {
            LOGGER.error(TIED_LINE, trace.name(), trace.value(), crash);
            return;
        }
        if (!CrashSection.isProven(trace.value())) {
            LOGGER.info("[Hotwire] {}: {}", trace.name(), trace.value());
            return;
        }
        String bar = "=".repeat(100);
        LOGGER.error("[Hotwire] If you are reading this, Hotwire caused this crash.\n{}\n[Hotwire] {}: {}\n{}", bar,
                trace.name(), trace.value(), bar, crash);
    }

    public static boolean isRebuilt(String binaryName) {
        GameReports reports = current;
        return reports != null && reports.rebuiltBy.containsKey(binaryName.replace('.', '/'));
    }

    public static @Nullable LastRebuild findLastRebuild(String binaryName) {
        GameReports reports = current;
        return reports == null ? null : reports.lastRebuilt.get(binaryName.replace('.', '/'));
    }

    static boolean isConnectionDrop(Throwable thrown) {
        StackTraceElement[] frames = thrown.getStackTrace();
        return thrown instanceof IOException && frames.length > 0
                && frames[0].getClassName().startsWith("sun.nio.ch.Socket");
    }

    static boolean isSentIn(Throwable thrown) {
        StackTraceElement[] frames = thrown.getStackTrace();
        if (thrown.getClass() != Error.class || frames.length == 0 || frames[0].isNativeMethod()) {
            return false;
        }
        String top = frames[0].getClassName();
        return top.startsWith("java.") || top.startsWith("jdk.") || top.startsWith("dev.moon.hotwire.");
    }

    private static final String CLOSE_WATCHDOG = "Watchdog (Client shutdown";

    static boolean isSlowClose(Throwable thrown) {
        return thrown.getClass() == Error.class && String.valueOf(thrown.getMessage()).startsWith(CLOSE_WATCHDOG);
    }

    private static boolean isAskedByLoad(StackTraceElement[] stack) {
        for (int at = stack.length - 1; at >= 0; at--) {
            if (stack[at].getClassName().startsWith("dev.moon.hotwire.")) {
                return false;
            }
            if (stack[at].getClassName().equals("java.lang.ClassLoader")
                    && stack[at].getMethodName().startsWith("defineClass")) {
                return at > 0;
            }
        }
        return false;
    }

    static CrashSection.Detail describeSlowClose(Throwable watched) {
        List<StackTraceElement> frames = Arrays.stream(watched.getStackTrace())
                .filter(frame -> !isJdk(frame.getClassName())).toList();
        if (frames.stream().anyMatch(frame -> frame.getClassName().equals("net.minecraft.CrashReport"))) {
            return new CrashSection.Detail("This crash", CrashSection.QUESTION + "NO. The window was closed while the"
                    + " game was going down on another crash; that crash's report is the one to read.");
        }
        boolean own = !frames.isEmpty() && frames.getFirst().getClassName().startsWith("dev.moon.hotwire.");
        if (own && isAskedByLoad(watched.getStackTrace())) {
            return new CrashSection.Detail("This crash", CrashSection.QUESTION + "UNKNOWN. The window was closed and"
                    + " the game had not ended 15 seconds later: its thread was loading a class at that moment, which"
                    + " Hotwire changes as it loads. What took the time is not in the trace.");
        }
        String stood = "The window was closed and the game had not ended 15 seconds later: its thread stood in "
                + (frames.isEmpty() ? "no code of its own" : frames.getFirst());
        return new CrashSection.Detail("This crash", CrashSection.QUESTION + (own
                ? "YES. " + stood + ". This one is Hotwire's: send the newest report under hotwire/reports."
                : "NO. " + stood + ", which is not Hotwire's code."));
    }

    static CrashSection.Detail describeDrop(Throwable dropped, long sinceChange) {
        return new CrashSection.Detail("This crash", CrashSection.QUESTION + (sinceChange >= 0 && sinceChange <= 120
                ? "MAYBE. The connection to the server dropped (" + dropped + "). A switch that held the game long"
                        + " enough can make a server drop it; otherwise it is the server's or the network's."
                : "NO. The connection to the server dropped (" + dropped + "), and Hotwire changed nothing "
                        + (sinceChange < 0 ? "this session" : "in the " + sinceChange / 60 + " minutes before")
                        + ": it is the server's or the network's."));
    }

    static CrashSection.Detail describeLostDevice(Throwable lost, long sinceChange, boolean caught) {
        if (sinceChange > 120 && !caught) {
            return new CrashSection.Detail("This crash", CrashSection.QUESTION + "NO. The graphics driver stopped"
                    + " answering (" + lost + "), and Hotwire's last change ended " + sinceChange + " s before: it is"
                    + " the driver's or the card's. " + CrashBlame.ONLY_AFTER);
        }
        return new CrashSection.Detail("This crash", CrashSection.QUESTION + (sinceChange >= 0
                ? "MAYBE. The graphics driver stopped answering (" + lost + "). A switch's reload gives it much to do"
                        + " at once; otherwise it is the driver's or the card's. Hotwire's last change "
                        + (sinceChange == 0 ? "was only just made." : "ended " + sinceChange + " s before.")
                : "NO. The graphics driver stopped answering (" + lost + "), and Hotwire changed nothing this session:"
                        + " it is the driver's or the card's."));
    }

    public static CrashSection.Detail describeTrace(Throwable crash) {
        Set<String> frames = new LinkedHashSet<>();
        Set<String> nearThrow = new LinkedHashSet<>();
        List<String> messages = new ArrayList<>();
        ClassLoader game = GameReports.class.getClassLoader();
        for (Throwable at : Causes.list(crash)) {
            StackTraceElement[] trace = Causes.getFrames(at);
            String handler = CrashSection.findOwnHandler(trace);
            if (handler != null) {
                nearThrow.add(handler);
            }
            readFrames(at instanceof MissingMember ? dropLinkFrames(trace) : trace,
                    name -> findModOf(name, game) != null, frames, nearThrow);
            messages.add(at.toString());
        }
        return keep(decide(crash, frames, nearThrow, messages, game), frames, messages);
    }

    private static CrashSection.Detail keep(CrashSection.Detail decided, Collection<String> frames,
            Collection<String> messages) {
        GameReports reports = current;
        if (reports != null) {
            reports.note(frames, messages, GameReports.class.getClassLoader());
            reports.lastDecision = decided.value();
        }
        return decided;
    }

    private static CrashSection.Detail decide(Throwable crash, Set<String> frames, Set<String> nearThrow,
            List<String> messages, ClassLoader game) {
        GameReports reports = current;
        String read = reports == null ? null : reports.findEmptiedRead(crash, game);
        Throwable innermost = Causes.findInnermost(crash);
        ActionJournal journal = ActionJournal.get();
        long sinceChange = journal.isChangeUnderWay() ? 0 : journal.countSecondsSinceChange();

        if (isConnectionDrop(innermost)) {
            return describeDrop(innermost, sinceChange);
        }
        if (Causes.isDeviceLost(crash)) {
            return describeLostDevice(innermost, sinceChange, journal.hasCaught());
        }
        if (isSlowClose(innermost)) {
            return describeSlowClose(innermost);
        }
        if (isSentIn(innermost)) {
            return new CrashSection.Detail("This crash", CrashSection.QUESTION + "UNKNOWN. A bare error ("
                    + innermost + ") was met at " + innermost.getStackTrace()[0] + ", which throws none, so the trace"
                    + " does not show what made it. To tell: play the same way without Hotwire; still crashes, not"
                    + " Hotwire's; does not, send the newest report under hotwire/reports.");
        }
        String neverThere = sinceChange < 0 ? findNeverThere(messages, game) : null;
        if (neverThere != null) {
            return new CrashSection.Detail("This crash", CrashSection.QUESTION + "NO. A mod asked for " + neverThere
                    + ", which the jar it is in does not have: these versions of the mods do not fit each other.");
        }
        boolean isNull = innermost instanceof NullPointerException;
        String duck = findDuckCastOf(crash);
        String proof = read != null && isNull ? "Hotwire emptied " + read + ", and the code that threw reads it"
                : duck != null ? "Hotwire gave loaded classes " + duck + " in a sidecar, and a cast to it was not"
                        + " bridged" : reports == null ? null : findHalfOff(findCast(innermost),
                                name -> findModOf(name, game), reports::isOffOrLeaving, journal.findCaughtJustBefore());
        CrashSection.Detail decided = describeTrace(frames, nearThrow, messages, Causes.getFrames(innermost), proof,
                read != null && !isNull
                ? List.of("the code that threw reads " + read + ", which Hotwire emptied") : List.of());
        return findAgainBeforeChange(decided, innermost, journal);
    }

    static CrashSection.Detail findAgainBeforeChange(CrashSection.Detail decided, Throwable innermost,
            ActionJournal journal) {
        StackTraceElement[] at = innermost.getStackTrace();
        String root = innermost + (at.length == 0 ? "" : " at " + at[0]);
        journal.noteCrashRoot(root);
        long first = journal.findCrashBeforeChange(root);
        if (first < 0 || !decided.value().contains(CrashSection.QUESTION + "MAYBE.")) {
            return decided;
        }
        return new CrashSection.Detail(decided.name(), CrashSection.QUESTION + "NO. The same crash came "
                + first / 60 + ":" + String.format(Locale.ROOT, "%02d", first % 60) + " into the game, before Hotwire"
                + " changed anything: " + innermost + ".");
    }

    private boolean isOffOrLeaving(String mod) {
        return mod.equals(crashOffUnderWay) || this.off.contains(mod);
    }

    static @Nullable String findHalfOff(String @Nullable [] cast, Function<String, @Nullable String> modOf,
            Predicate<String> off, ActionJournal.@Nullable CaughtCrash before) {
        if (cast == null || !GameNames.isGame(cast[0]) || (before != null && before.what().contains(cast[0]))) {
            return null;
        }
        String mod = modOf.apply(cast[1]);
        return mod == null || !off.test(mod) ? null : "Hotwire turned " + mod + " off, and code of it still ran on "
                + cast[0] + ", which no longer had its part";
    }

    public static @Nullable String findDuckCastOf(Throwable crash) {
        String[] cast = findCast(Causes.findInnermost(crash));
        if (cast == null) {
            return null;
        }
        String duck = cast[1].replace('.', '/');
        if (!Linker.getEverDucks().contains(duck)) {
            return null;
        }
        try {
            Class<?> type = Class.forName(cast[0], false, GameReports.class.getClassLoader());
            return Linker.carriesClass(duck, type) ? cast[1] : null;
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    static String @Nullable [] findCast(Throwable thrown) {
        String message = thrown instanceof ClassCastException ? thrown.getMessage() : null;
        if (message == null) {
            return null;
        }
        if (message.startsWith(CAST_THROUGH)) {
            int to = message.indexOf(" to ", CAST_THROUGH.length());
            return to < 0 ? null : new String[] {message.substring(CAST_THROUGH.length(), to),
                    message.substring(to + " to ".length()).trim()};
        }
        int at = message.indexOf(CAST_TO);
        if (!message.startsWith("class ") || at < 0) {
            return null;
        }
        int from = at + CAST_TO.length();
        int end = message.indexOf(' ', from);
        return new String[] {message.substring("class ".length(), at - 1),
                end < 0 ? message.substring(from) : message.substring(from, end)};
    }

    private static final String CAST_THROUGH = "Cannot cast ";
    private static final String CAST_TO = "cannot be cast to class ";

    private static final Set<String> PASSED_THROUGH = Set.of("dev.moon.hotwire.rebuild.TransformerChain$Link");

    private static final String REFLECTION = "dev.moon.hotwire.redefine.SidecarReflection";
    private static final String LINK_PACKAGE = "dev.moon.hotwire.redefine.";

    static void readFrames(StackTraceElement[] trace, Predicate<String> isModsCode, Set<String> frames,
            Set<String> nearThrow) {
        boolean near = true;
        boolean first = true;
        for (int at = 0; at < trace.length; at++) {
            String type = trace[at].getClassName();
            frames.add(type);
            boolean askedForTheMod = type.equals(REFLECTION) && first && at > 0;
            if (near && !askedForTheMod && (first || !PASSED_THROUGH.contains(type))) {
                nearThrow.add(type);
                near = !isModsCode.test(type);
            }
            first &= isJdk(type);
        }
    }

    static StackTraceElement[] dropLinkFrames(StackTraceElement[] trace) {
        int at = 0;
        while (at < trace.length && (isJdk(trace[at].getClassName())
                || trace[at].getClassName().startsWith(LINK_PACKAGE))) {
            at++;
        }
        return Arrays.copyOfRange(trace, at, trace.length);
    }

    private static boolean isJdk(String type) {
        return type.startsWith("java.") || type.startsWith("jdk.") || type.startsWith("sun.");
    }

    public static void noteEmptied(String owner, String field) {
        GameReports reports = current;
        if (reports != null) {
            reports.emptied.add(owner + "." + field);
        }
    }

    public static void noteFilled(String owner, String field) {
        GameReports reports = current;
        if (reports != null) {
            reports.emptied.remove(owner + "." + field);
        }
    }

    private @Nullable String findEmptiedRead(Throwable crash, ClassLoader game) {
        if (this.emptied.isEmpty()) {
            return null;
        }
        for (Throwable at : Causes.list(crash)) {
            for (StackTraceElement frame : Arrays.stream(at.getStackTrace()).limit(NEAR_FRAMES).toList()) {
                String read = this.findEmptiedRead(frame, game);
                if (read != null) {
                    return read;
                }
            }
        }
        return null;
    }

    private static final Pattern NO_METHOD =
            Pattern.compile("NoSuchMethodError: '\\S+ ([\\w.$]+)\\.([\\w$<>]+)\\(");

    static @Nullable String findNeverThere(List<String> messages, ClassLoader game) {
        Matcher asked = NO_METHOD.matcher(messages.isEmpty() ? "" : messages.getLast());
        if (!asked.find() || asked.group(2).contains("$") || GameNames.isGame(asked.group(1))) {
            return null;
        }
        Deque<String> next = new ArrayDeque<>(List.of(asked.group(1).replace('.', '/')));
        Set<String> seen = new HashSet<>();
        while (!next.isEmpty()) {
            String type = next.removeFirst();
            if (!seen.add(type)) {
                continue;
            }
            try (InputStream in = game.getResourceAsStream(type + ".class")) {
                if (in == null) {
                    return null;
                }
                ClassHeader header = ClassHeader.of(in.readAllBytes());
                if (header.methods().stream().anyMatch(one -> one.name().equals(asked.group(2)))) {
                    return null;
                }
                next.addAll(header.findAbove());
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return asked.group(1) + "." + asked.group(2);
    }

    private @Nullable String findEmptiedRead(StackTraceElement frame, ClassLoader game) {
        try (InputStream in = game.getResourceAsStream(frame.getClassName().replace('.', '/') + ".class")) {
            if (in == null) {
                return null;
            }
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                if (!method.name.equals(frame.getMethodName())) {
                    continue;
                }
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof FieldInsnNode field
                            && this.emptied.contains(field.owner + "." + field.name)) {
                        return field.owner.substring(field.owner.lastIndexOf('/') + 1) + "." + field.name;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
        }
        return null;
    }

    public static String findNamedClass(String frameClass) {
        int hidden = frameClass.indexOf('/');
        String named = hidden < 0 ? frameClass : frameClass.substring(0, hidden);
        int lambda = named.indexOf("$$Lambda");
        return lambda < 0 ? named : named.substring(0, lambda);
    }

    private static @Nullable String findModOf(String name, ClassLoader game) {
        try {
            return Owners.findModOf(Class.forName(findNamedClass(name), false, game));
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    public static Map<String, String> listCrashDetails(Throwable crash) {
        Map<String, String> details = new LinkedHashMap<>();
        for (CrashSection.Detail detail : getCrashSection().details()) {
            details.put(CrashSection.TITLE + ": " + detail.name(), detail.value());
        }
        CrashSection.Detail trace = describeTrace(crash);
        details.put(CrashSection.TITLE + ": " + trace.name(), trace.value());

        if (CrashSection.isProven(trace.value())) {
            details.put("!!! If you are reading this, Hotwire caused this crash", trace.value());
        }
        return details;
    }

    public static void onCrashSaved(Path file, Throwable crash) {
        try {
            CrashSection.Detail trace = describeTrace(crash);
            boolean cleared = CrashBlame.answerOf(trace.value()) == CrashBlame.Answer.NOT_OURS;
            if (countRepeat(crash, cleared)) {
                return;
            }
            logCrashDecision(trace, crash);
            if (!cleared) {
                tellCrashSaved(file);
            }
        } catch (RuntimeException | Error e) {
            LOGGER.error("[Hotwire] the report of the crash in {} is left to the next launch: {}", file.getFileName(),
                    e.toString());
        }
    }

    public static CrashSection.Detail describeTrace(Collection<String> frames, Collection<String> nearThrow,
            Collection<String> messages) {
        return keep(describeTrace(frames, nearThrow, messages, new StackTraceElement[0], null, List.of()), frames,
                messages);
    }

    private static CrashSection.Detail describeTrace(Collection<String> frames, Collection<String> nearThrow,
            Collection<String> messages, StackTraceElement[] thrown, @Nullable String proof, List<String> ties) {
        GameReports reports = current;
        ActionJournal journal = ActionJournal.get();
        ActionJournal.CaughtCrash before = journal.findCaughtJustBefore();
        String first = before == null ? null : before.decision();
        String what = before == null ? "" : before.what();
        if (reports == null) {
            return CrashBlame.withFirst(CrashBlame.decide(CrashSection.describeTrace(frames, nearThrow, messages,
                    name -> null, Set.of(), name -> null, id -> id), new CrashBlame.Session(null, false, proof, ties,
                    journal.getLastChange(), journal.countSecondsSinceChange(), journal.hasCaught(), first)), what);
        }
        Set<String> switched = new HashSet<>(reports.off);
        switched.addAll(reports.added);
        ClassLoader game = GameReports.class.getClassLoader();
        CrashSection.Detail trace = CrashBlame.withThrower(CrashSection.describeTrace(frames, nearThrow, messages,
                reports.rebuiltBy::get, switched, name -> findModOf(name, game), reports.nameOf), thrown,
                name -> findModOf(name, game), reports.nameOf);

        String now = crashOffUnderWay != null ? null : reports.underWay;
        return CrashBlame.withFirst(CrashBlame.decide(trace, new CrashBlame.Session(now, reports.fullBefore, proof,
                ties, journal.getLastChange(), journal.countSecondsSinceChange(), journal.hasCaught(), first)), what);
    }

    private String describeSpan() {
        LocalTime now = LocalTime.now(ZoneId.systemDefault());
        LocalTime from = this.begun.equals(LocalTime.MIN) ? now.minusMinutes(1) : this.begun;
        return SPAN.format(from) + "-" + SPAN.format(now.plusSeconds(1));
    }

    public synchronized Report reportSwitch(ModSwitcher.Result result, Set<String> off, Report.OffCheck offCheck,
            Map<String, Map<String, Integer>> removed, Map<String, Map<String, Integer>> restored,
            List<Report.Failure> faults) {
        Report.Operation operation = result.plan().direction() == SwitchPlan.Direction.OFF ? Report.Operation.OFF
                : Report.Operation.ON;
        Map<String, String> names = new HashMap<>();
        result.plan().order().forEach(id -> names.put(id, this.nameOf.apply(id)));
        long millis = result instanceof ModSwitcher.Result.Done done ? done.millis() : 0;
        Report report = Report.of(operation, this.machine, names, result, removed, restored,
                List.of(new Report.Timing("switch", millis)), offCheck).withFaults(faults);
        if (result instanceof ModSwitcher.Result.Done done) {
            this.redefined.addAll(done.applied().rebuilt());
        }
        this.off = Set.copyOf(off);
        this.last = report;
        this.tell(report);
        this.write(report);
        return report;
    }

    public synchronized void onAdded(List<String> ids, ModSwitcher.Result switched, long millis) {
        this.added.addAll(ids);
        this.store(Report.of(Report.Operation.ADD, this.machine, this.getNames(ids), ids, getApplyResult(switched),
                List.of(new Report.Timing("add", millis)), switched instanceof ModSwitcher.Result.Failed failed
                        ? Report.Failure.of("switch on", null, failed.cause()) : null));
    }

    public synchronized void onAddFailed(String jar, Throwable cause, long millis) {
        this.store(Report.of(Report.Operation.ADD, this.machine, Map.of(), List.of(jar),
                new SwitchApplier.ApplyResult(List.of(), List.of(), List.of()),
                List.of(new Report.Timing("add", millis)), Report.Failure.of("add", null, cause)));
    }

    public synchronized void onUpdated(ModUpdater.Result result, long millis) {
        Report report = switch (result) {
            case ModUpdater.Result.Updated updated -> Report.of(Report.Operation.UPDATE, this.machine,
                    this.getNames(List.of(updated.id())), List.of(updated.id()), updated.applied(),
                    List.of(new Report.Timing("update", millis)), null);
            case ModUpdater.Result.Queued queued -> Report.of(Report.Operation.UPDATE, this.machine,
                    this.getNames(List.of(queued.id())), List.of(queued.id()),
                    new SwitchApplier.ApplyResult(List.of(), List.of(), List.of()),
                    List.of(new Report.Timing("queue", millis)), null);
            case ModUpdater.Result.Refused refused -> null;
            case ModUpdater.Result.Failed failed -> Report.of(Report.Operation.UPDATE, this.machine, Map.of(),
                    List.of(), new SwitchApplier.ApplyResult(List.of(), List.of(), List.of()),
                    List.of(new Report.Timing("update", millis)), Report.Failure.of("update", null, failed.cause()));
        };
        this.store(report);
    }

    private void store(@Nullable Report report) {
        if (report == null) {
            return;
        }

        List<Report.Failure> faults = new ArrayList<>(this.outerFaults);
        this.outerFaults.clear();
        faults.addAll(SwitchFaults.take());
        Report told = report.withFaults(List.copyOf(faults));
        this.redefined.addAll(told.rebuilt());
        this.last = told;
        this.tell(told);
        this.write(told);
    }

    private void tell(Report report) {
        if (report.plan().order().isEmpty()) {
            return;
        }
        List<String> order = report.plan().order();

        String asked = report.operation() == Report.Operation.ADD ? order.getLast() : order.getFirst();
        String name = report.nameOf(asked);
        String line = LocalTime.now(ZoneId.systemDefault()).withNano(0) + " " + report.operation().getWords() + " "
                + asked + (name.equals(asked) ? "" : " (" + name + ")");
        if (order.size() > 1) {
            line += ", " + (order.size() - 1) + (report.operation() == Report.Operation.ADD ? " nested" : " with it");
        }
        if (report.plan().isRefused()) {
            line += ": refused, nothing changed";
        } else if (!report.failures().isEmpty()) {
            line += ": failed, nothing changed";
        } else {
            line += ": " + report.rebuilt().size() + " classes redefined" + switch (report.offCheck()) {
                case Report.OffCheck.AllOff allOff -> "";
                case Report.OffCheck.PartlyOff partly -> ", partly off";
                case Report.OffCheck.NotRun notRun -> "";
            } + (report.faults().isEmpty() ? "" : ", with faults");
        }
        this.story.add(line);

        LastRebuild last = new LastRebuild(List.copyOf(report.operation() == Report.Operation.ADD ? order.reversed()
                : order), System.nanoTime());
        String span = this.describeSpan();
        for (String rebuilt : report.rebuilt()) {
            this.rebuiltBy.putIfAbsent(rebuilt, line);
            this.lastRebuilt.put(rebuilt, last);
            this.ranWhen.put(rebuilt, span);
        }
    }

    public void onRebuilt(Collection<String> classes, String line) {
        this.story.add(line + ": " + classes.size() + " classes redefined");
        classes.forEach(rebuilt -> this.rebuiltBy.putIfAbsent(rebuilt, line));
        String span = this.describeSpan();
        classes.forEach(rebuilt -> this.ranWhen.put(rebuilt, span));
    }

    private Map<String, String> getNames(List<String> ids) {
        Map<String, String> names = new HashMap<>();
        ids.forEach(id -> names.put(id, this.nameOf.apply(id)));
        return names;
    }

    private static SwitchApplier.ApplyResult getApplyResult(ModSwitcher.Result switched) {
        return switched instanceof ModSwitcher.Result.Done done ? done.applied()
                : new SwitchApplier.ApplyResult(List.of(), List.of(), List.of());
    }

    Optional<Path> findLastSessionCrash() {
        Path game = FabricLoader.getInstance().getGameDir();
        Path marker = game.resolve("hotwire").resolve("last-session.txt");
        Optional<Path> crash = Optional.empty();
        try {
            Instant last = Files.isRegularFile(marker) ? readStart(marker) : null;
            if (last != null) {
                this.lastSessionStart = last;
                Set<String> reported = readReported(game);
                List<Path> found = new ArrayList<>(listWrittenAfter(game.resolve("crash-reports"), ".txt", last));
                found.addAll(listWrittenAfter(game, ".log", last).stream()
                        .filter(file -> file.getFileName().toString().startsWith("hs_err")).toList());
                crash = found.stream().filter(file -> !reported.contains(String.valueOf(file.getFileName())))
                        .filter(file -> {
                            try {
                                return Files.getLastModifiedTime(file).toInstant().isBefore(this.began);
                            } catch (IOException e) {
                                return false;
                            }
                        }).filter(file -> !isOutlived(file, game)).filter(GameReports::namesHotwire)
                        .reduce((first, second) -> second);

                Path freeze = game.resolve("hotwire").resolve("logs").resolve(FreezeDump.FILE);
                if (crash.isEmpty() && Files.isRegularFile(freeze)) {
                    Instant written = Files.getLastModifiedTime(freeze).toInstant();
                    Instant started = Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
                    if (written.isAfter(last) && written.isBefore(started)) {
                        Path journal = game.resolve("hotwire").resolve("logs").resolve(ActionJournal.LAST);
                        if (FreezeBlame.isHotwires(read(freeze), Files.isRegularFile(journal) ? read(journal) : "")) {
                            crash = Optional.of(freeze);
                        } else {
                            LOGGER.info("[Hotwire] the game froze last session with no part of Hotwire's in it");
                        }
                    }
                }
            }
            AtomicFiles.writeString(marker, this.began.toString());

            Files.deleteIfExists(game.resolve("hotwire").resolve("reported-crashes.txt"));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the last session's start could not be read or kept", e);
        }
        return crash;
    }

    static @Nullable Instant readStart(Path marker) throws IOException {
        try {
            return Instant.parse(Files.readString(marker).strip());
        } catch (DateTimeParseException | MalformedInputException e) {
            LOGGER.info("[Hotwire] the last session's start could not be read, so it is left out: {}", e.toString());
            return null;
        }
    }

    Optional<Path> findLastSessionCrashFile() {
        Instant last = this.lastSessionStart;
        if (last == null || this.lastThrow != null || !this.story.isEmpty()) {
            return Optional.empty();
        }
        Path game = FabricLoader.getInstance().getGameDir();
        List<Path> found = new ArrayList<>(listWrittenAfter(game.resolve("crash-reports"), ".txt", last));
        found.addAll(listWrittenAfter(game, ".log", last).stream()
                .filter(file -> file.getFileName().toString().startsWith("hs_err")).toList());
        return found.stream().filter(this::isFromLastSession).max(Comparator.comparing(GameReports::getWritten));
    }

    private static Instant getWritten(Path file) {
        try {
            return Files.getLastModifiedTime(file).toInstant();
        } catch (IOException e) {
            return Instant.MIN;
        }
    }

    static final long OUTLIVED_SECONDS = 120;

    private static Instant findLastWrite(Path logs) {
        Instant wrote = Instant.MIN;
        for (String name : List.of(HotwireLog.LAST, ActionJournal.LAST)) {
            Instant one = getWritten(logs.resolve(name));
            wrote = one.isAfter(wrote) ? one : wrote;
        }
        return wrote;
    }

    static final long UNLOGGED_SECONDS = 6 * 3600;

    static boolean isUnlogged(Instant crashWritten, Instant sessionWrote) {
        return !crashWritten.equals(Instant.MIN) && !sessionWrote.equals(Instant.MIN)
                && crashWritten.isAfter(sessionWrote.plusSeconds(UNLOGGED_SECONDS));
    }

    private static boolean isOutlived(Path crash, Path game) {
        Instant wrote = findLastWrite(game.resolve("hotwire").resolve("logs"));
        boolean outlived = isOutlived(getWritten(crash), wrote);
        if (outlived) {
            LOGGER.info("[Hotwire] the last session went on after {}: no crash of its end", crash.getFileName());
        }
        return outlived;
    }

    static boolean isOutlived(Instant crashWritten, Instant sessionWrote) {
        return !crashWritten.equals(Instant.MIN) && sessionWrote.isAfter(crashWritten.plusSeconds(OUTLIVED_SECONDS));
    }

    private static boolean namesHotwire(Path file) {
        String text = read(file);
        if (file.getFileName().toString().startsWith("hs_err")) {
            return NativeBlame.of(NativeCrash.read(text), false).part() == NativeBlame.Part.HOTWIRE;
        }
        int at = text.indexOf("Hotwire involved? ");
        if (at >= 0) {
            int end = text.indexOf('\n', at);
            return CrashBlame.answerOf(text.substring(at, end < 0 ? text.length() : end)) != CrashBlame.Answer.NOT_OURS;
        }

        return text.contains("dev.moon.hotwire") || text.contains("dev/moon/hotwire")
                || text.contains("from mod hotwire");
    }

    private boolean isFromLastSession(Path file) {
        try {
            return Files.getLastModifiedTime(file).toInstant().isBefore(this.began);
        } catch (IOException e) {
            return false;
        }
    }

    Path writeBundle(String title, String why, List<TidyLog.Mod> mods, List<Path> extra, String environment)
            throws IOException {
        synchronized (this.bundling) {
            return this.writeBundleNow(title, why, mods, extra, environment);
        }
    }

    private Path writeBundleNow(String title, String why, List<TidyLog.Mod> mods, List<Path> extra,
            String environment) throws IOException {
        this.onWritten();
        Path game = FabricLoader.getInstance().getGameDir();
        Map<String, String> texts = new LinkedHashMap<>();

        texts.put(Diagnosis.FILE, "");

        texts.put(OtherFiles.FILE, OtherFiles.describe(game, this.folder, this.began));
        Path log = game.resolve("logs").resolve("latest.log");
        Instant now = Instant.now();
        Path logs = game.resolve("hotwire").resolve("logs");

        Instant since = this.lastSessionStart;
        boolean froze = FreezeDump.isRecent(logs.resolve(FreezeDump.FILE))
                && getWritten(logs.resolve(FreezeDump.FILE)).isAfter(since != null ? since : this.began);

        String told = froze ? read(logs.resolve(FreezeDump.FILE)).lines().limit(3).collect(Collectors.joining(" "))
                + " " + why : why;
        texts.put("latest.log", TidyLog.write(told, WHEN.format(now), this.details.describeMachine(), mods,
                Files.isRegularFile(log) ? getTail(read(log)) : "(the game wrote no log)\n"));
        HotwireLog.flush();

        boolean lastSession = froze || extra.stream().anyMatch(this::isFromLastSession);

        boolean unlogged = !froze && extra.stream().anyMatch(file -> isUnlogged(getWritten(file),
                findLastWrite(logs)));
        if (unlogged) {
            told += " Hotwire has no log of that session: its last log ends " + WHEN.format(findLastWrite(logs))
                    + ", long before that crash, so that log is left out.";
        }
        LastThrow about = lastSession ? null : this.lastThrow;
        if (about == null && !extra.isEmpty()) {
            String crash = read(extra.get(0));
            about = new LastThrow(Diagnosis.readMessages(crash), Diagnosis.readFrames(crash),
                    Diagnosis.readSuspectedMods(crash), List.of());
        }
        boolean ofLast = lastSession && !unlogged;
        Path whole = logs.resolve(ofLast ? HotwireLog.LAST : HotwireLog.FILE);

        ActionJournal.get().flush();
        Path journal = logs.resolve(ofLast ? ActionJournal.LAST : ActionJournal.FILE);

        String decision = lastSession || this.lastDecision.isEmpty() ? ""
                : "Whose crash\n  " + this.lastDecision + "\n\n";
        texts.put(Diagnosis.FILE, OutdatedNotice.note() + decision
                + (Files.isRegularFile(journal) ? Diagnosis.describeJournal(read(journal), ofLast ? 0
                        : ManagementFactory.getRuntimeMXBean().getStartTime()) : "")
                + Diagnosis.write(told, about == null ? List.of() : about.messages(),
                about == null ? List.of() : about.frames(), about == null ? List.of() : about.mods(),
                about == null ? List.of() : about.spans(), Files.isRegularFile(whole) ? read(whole) : "",
                ofLast ? "the last session" : "this session"));

        Path pending = game.resolve("hotwire").resolve("updates.json");
        if (Files.isRegularFile(pending)) {
            texts.put("hotwire-updates.json", read(pending));
        }

        Path swapped = game.resolve("hotwire").resolve("logs").resolve(SwapAtClose.LAST_LOGS);
        if (Files.isRegularFile(swapped)) {
            texts.put("hotwire-last-close.log", read(swapped));
        }

        Path worlds = game.resolve("hotwire").resolve(WorldContentRecord.History.FILE);
        if (Files.isRegularFile(worlds)) {
            List<String> lines = read(worlds).lines().toList();
            texts.put("hotwire-" + WorldContentRecord.History.FILE,
                    String.join("\n", lines.subList(Math.max(0, lines.size() - WORLD_LOG_LINES), lines.size())));
        }

        for (String name : List.of(HotwireLog.START_FAILURE, SwapAtClose.LAST_LOGS)) {
            if (Files.isRegularFile(logs.resolve(name))) {
                texts.put("hotwire-" + name, read(logs.resolve(name)));
            }
        }

        if (froze) {
            texts.put("hotwire-" + FreezeDump.FILE, read(logs.resolve(FreezeDump.FILE)));
        }
        if (FreezeDump.isRecent(logs.resolve(FreezeDump.PAUSE_FILE))) {
            texts.put("hotwire-" + FreezeDump.PAUSE_FILE, read(logs.resolve(FreezeDump.PAUSE_FILE)));
        }
        for (String name : ofLast ? List.of(HotwireLog.FILE, HotwireLog.LAST) : List.of(HotwireLog.FILE)) {
            if (Files.isRegularFile(logs.resolve(name))) {
                texts.put("hotwire-" + name, getTail(read(logs.resolve(name))));
            }
        }
        if (Files.isRegularFile(logs.resolve(HotwireLog.STARTUP))) {
            texts.put("hotwire-" + HotwireLog.STARTUP, read(logs.resolve(HotwireLog.STARTUP)));
        }
        ActionJournal.get().flush();
        for (String name : ofLast ? List.of(ActionJournal.FILE, ActionJournal.LAST)
                : List.of(ActionJournal.FILE)) {
            if (Files.isRegularFile(logs.resolve(name))) {
                texts.put("hotwire-" + name, read(logs.resolve(name)));
            }
        }
        texts.put("hotwire-environment.txt", environment);

        this.listSince(this.folder, ".txt").stream()
                .filter(file -> !String.valueOf(file.getFileName()).startsWith("Hotwire "))
                .forEach(file -> texts.put("reports/" + file.getFileName(), read(file)));
        this.listSince(game.resolve("crash-reports"), ".txt")
                .forEach(file -> texts.put("crash-reports/" + file.getFileName(), read(file)));
        extra.forEach(file -> texts.put("crash-reports/" + file.getFileName(), read(file)));
        this.listSince(game, ".log").stream().filter(file -> file.getFileName().toString().startsWith("hs_err"))
                .forEach(file -> texts.put("jvm-crashes/" + file.getFileName(), read(file)));
        Path zip = ReportBundle.write(this.folder, now, title, this.machine.hotwireVersion(), texts,
                Set.of(this.details.getPlayerName()));
        return zip;
    }

    private void note(Collection<String> frames, Collection<String> messages, ClassLoader game) {
        Set<String> mods = new TreeSet<>();
        Set<String> spans = new TreeSet<>();
        for (String frame : frames) {
            try {
                String mod = Owners.findModOf(Class.forName(frame, false, game));
                if (mod != null) {
                    mods.add(mod);
                }
            } catch (ClassNotFoundException | LinkageError e) {
            }
            String slashed = frame.replace('.', '/');
            String span = this.ranWhen.get(slashed);
            if (span != null) {
                spans.add(span);
            }
            LastRebuild last = this.lastRebuilt.get(slashed);
            if (last != null) {
                mods.addAll(last.ids());
            }
        }
        this.lastThrow = new LastThrow(List.copyOf(messages), List.copyOf(frames), List.copyOf(mods),
                List.copyOf(spans));
    }

    private List<Path> listSince(Path folder, String suffix) {
        return listWrittenAfter(folder, suffix, this.began);
    }

    private static List<Path> listWrittenAfter(Path folder, String suffix, Instant then) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> file.getFileName().toString().endsWith(suffix)).filter(file -> {
                try {
                    return Files.getLastModifiedTime(file).toInstant().isAfter(then);
                } catch (IOException e) {
                    return false;
                }
            }).sorted().toList();
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] could not list {} for the report", folder, e);
            return List.of();
        }
    }

    private static String read(Path file) {
        try (SeekableByteChannel in = Files.newByteChannel(file)) {
            long size = in.size();
            int length = (int) Math.min(size, MOST_READ);
            in.position(size - length);
            ByteBuffer bytes = ByteBuffer.allocate(length);

            while (bytes.hasRemaining()) {
                bytes.limit(Math.min(bytes.capacity(), bytes.position() + 64 * 1024));
                if (in.read(bytes) < 0) {
                    break;
                }
                bytes.limit(bytes.capacity());
            }

            return new String(bytes.array(), 0, bytes.position(), StandardCharsets.UTF_8);
        } catch (IOException | UncheckedIOException e) {
            return "(could not be read: " + e + ")";
        }
    }

    private static String getTail(String log) {
        int retain = 4_000_000;
        return log.length() <= retain ? log : log.substring(log.length() - retain);
    }

    private final Object bundling = new Object();

    private void write(Report report) {
        Instant written = Instant.now();
        this.writer.execute(() -> {
            try {
                ReportWriter.write(report, written, this.folder);
            } catch (IOException e) {
                LOGGER.warn("[Hotwire] could not write the report to {}", this.folder, e);
            }
        });
    }

    private void onWritten() {
        try {
            this.writer.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            LOGGER.warn("[Hotwire] the reports still being written are left out of the bundle", e);
        }
    }

}
