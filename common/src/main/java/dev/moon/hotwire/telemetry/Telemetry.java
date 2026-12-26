package dev.moon.hotwire.telemetry;

import com.sun.management.OperatingSystemMXBean;
import dev.moon.hotwire.modrinth.Downloads;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.ThreadFrames;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

public final class Telemetry {
    static final int SESSION_CAP = 20;
    private static final int FRAMES = 30;

    private static final int OUTERMOST = 10;

    private static final int CYCLE = 16;

    private static final int JDK_RUN = 4;
    private static final int CAUSES = 4;
    private static final int MODS = 8;
    private static final int DID = 30;
    private static final int TRAIL = 50;
    private static final int VALUE = 400;

    private static final int CONSTANT_FRAMES = 3;
    private static final int ITEMS = 24;

    private static final int STRING_CONSTANT = 8;

    private static final Pattern SENTENCE_GAP = Pattern.compile("[\\x01\\x02]|%[0-9$.,+-]*[a-zA-Z]|\\{[0-9]*}");
    private static final String BLANK = "\u2026";
    private static final Pattern LOADER_ADDRESS = Pattern.compile("' @[0-9a-f]+");
    private static final Pattern JVM_NULL = Pattern.compile(
            "Cannot (invoke|read|load|store|assign|throw|enter|exit) .*");

    private static final Pattern QUOTED_NAME = Pattern.compile("\"[A-Za-z0-9_$.<>\\[\\](), ]{1,300}\"");
    private static final Pattern GAPS = Pattern.compile("\\s+");

    private static final Pattern FOLDER = Pattern.compile("[A-Za-z]:[\\\\/]|/home/|/Users/|file:");

    private static final Set<String> NULL_WORDS = Set.of("Cannot", "invoke", "read", "field", "assign", "load", "from",
            "store", "to", "array", "the", "length", "throw", "exception", "enter", "exit", "synchronized", "block",
            "because", "return", "value", "of", "is", "null", "int", "long", "short", "byte", "char", "float",
            "double", "boolean", "object");

    private static final Pattern PARTS = Pattern.compile("[\\s,\\[\\]{}()=;<>|\"']+");

    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(\\.[0-9]+)?(ms|s|MB|KB|%|x)?");

    private static final Set<String> WORDS = Set.of(
            "a", "able", "about", "access", "accessed", "after", "already", "an", "and", "any", "are", "array", "as",
            "aside", "at", "attempt", "back", "be", "because", "been", "before", "bind", "blit", "blitted", "block",
            "bound", "but", "by", "bytes", "call", "called", "can", "cannot", "cast", "caused", "class", "classes",
            "close", "closed", "compile", "config", "could", "couldn", "create", "critical", "current", "cycle",
            "default", "defined", "device", "did", "disk", "does", "done", "duplicate", "during", "element", "empty",
            "encountered", "ended", "enough", "entries", "entry", "error", "exception", "exist", "exists", "expected",
            "failed", "fence", "field", "fields", "file", "find", "font", "for", "formed", "found", "fragment",
            "frame", "from", "frozen", "game", "get", "gone", "got", "has", "have", "id", "if", "illegal", "image",
            "in", "index", "init", "initialize", "initialized", "instance", "interrupted", "invalid", "invoke", "is",
            "it", "its", "jar", "jars", "kb", "key", "layer", "leaves", "left", "length", "link", "linked", "load",
            "loaded", "loading", "lock", "malformed", "mb", "method", "methods", "missing", "mixin", "model", "moved",
            "moving", "ms", "must", "no", "non", "not", "null", "object", "of", "off", "on", "one", "optional", "or",
            "out", "over", "pipeline", "pipelines", "present", "program", "programs", "property", "queue", "queued",
            "reached", "register", "registered", "registry", "required", "return", "returned", "s", "same", "set",
            "shader", "size", "source", "space", "state", "static", "still", "stream", "submission", "submit", "such",
            "surface", "swapper", "t", "tag", "taken", "target", "texture", "textures", "than", "that", "the", "there",
            "this", "thread", "ticks", "timed", "timeout", "to", "too", "transform", "tries", "type", "unable",
            "unbound", "unexpected", "unknown", "use", "value", "vertex", "wait", "waiting", "waits", "was", "well",
            "when", "while", "with", "without", "wrong", "zip",

            "another", "available", "being", "busy", "cloud", "denied", "directory", "drive", "filename", "folder",
            "incorrect", "locked", "longer", "media", "name", "network", "only", "operation", "parameter", "path",
            "permission", "permitted", "point", "portion", "process", "protected", "provider", "read", "ready",
            "reparse", "request", "root", "running", "sharing", "specified", "supported", "sync", "syntax", "system",
            "used", "valid", "violation", "volume", "write",

            "abstract", "final", "implementing", "inherit", "interface", "native", "subclass", "superclass");

    private static final Pattern VERSION = Pattern.compile("[0-9]+(\\.[0-9]+){1,2}([-+][a-z0-9.]{1,24})?");

    private static final Pattern RESOURCE = Pattern.compile("([a-z0-9_.-]+):[a-z0-9_./-]+(#[a-z0-9_]+)?");

    private static final Pattern JAR = Pattern.compile("[A-Za-z0-9_.+-]{1,96}\\.(jar|json)");
    private static final Pattern GAME_CLASS = Pattern.compile("[A-Za-z0-9_/$]+");

    private static final Pattern END = Pattern.compile("[.:!?]+$");

    private static final Pattern MOD_HANDLER = Pattern.compile("([a-z0-9_.-]+)\\$[A-Za-z_][A-Za-z0-9_$]*");
    private static final Pattern MADE_NAME = Pattern.compile(
            "(method|class|field|comp)_[0-9]+|lambda\\$.*|true|false|null|off|on"

            + "|unnamed|module|loader|app|knot|platform");
    private static final String LAST = "([A-Za-z0-9_$]*[A-Z$][A-Za-z0-9_$]{3,}|(method|class|field|comp)_[0-9]+)"
            + "([#:]{1,2}[A-Za-z0-9_$<>]+)?(/0x[0-9a-f]+)?";

    private static final Pattern DOTTED = Pattern.compile("L?([a-z][a-z0-9_]*\\.)+" + LAST);

    private static final Pattern DOTTED_METHOD = Pattern.compile("([a-z][a-z0-9_]*\\.){2,}" + LAST
            + "\\.[a-z]+[A-Z][A-Za-z0-9_$]*");

    private static final Pattern FRAME = Pattern.compile("([a-z.]+/)?(java|jdk|sun|org\\.lwjgl|net\\.minecraft"
            + "|com\\.mojang|dev\\.moon)\\.([a-z0-9_]+\\.)*[A-Z][A-Za-z0-9_$]*\\.[A-Za-z0-9_$<>]+");

    private static final Pattern SLASHED = Pattern.compile(
            "L?(net|com|org|dev|io|me|ca|de|gg|java|javax|jdk|sun|it|eu|fr|uk|team|xyz|tv)/([a-z][a-z0-9_]*/)+"
                    + LAST);

    private static final long START = System.nanoTime();

    private static final Deque<String> DONE = new ArrayDeque<>();

    private static final Map<Object, Begun> UNDER_WAY = new ConcurrentHashMap<>();

    private static final long STANDING = TimeUnit.SECONDS.toNanos(10);
    private record Standing(@Nullable Begun during, @Nullable Throwable frames, long nanos) {
    }
    private static volatile @Nullable Standing standing;
    private record Begun(String kind, String mods, long nanos) {
    }

    private static final Deque<Object[]> SAID = new ArrayDeque<>();

    private static volatile List<String> lastMods = List.of();
    private static final Deque<String> GRAPHICS_SAID = new ArrayDeque<>();
    private static final int GRAPHICS_LINES = 4;

    private static final Deque<String> NATIVES = new ArrayDeque<>();
    private static final int NATIVE_LINES = 4;

    private static final Map<String, Count> COUNTS = new ConcurrentHashMap<>();

    private static final Set<String> CHANGED = ConcurrentHashMap.newKeySet();
    private static final Set<String> CHANGES = Set.of("add", "off", "on", "update");

    private static final Set<String> WATCHED = Set.of("freeze", "halt");

    private static volatile Function<String, @Nullable Class<?>> loadedClasses = name -> null;

    private static volatile Function<Class<?>, byte @Nullable []> runningBytes = type -> null;
    private static volatile Predicate<String> asLaunched = name -> true;

    private static final Pattern MADE_NUMBERS = Pattern.compile(
            "(?<=\\$)[a-z]{3}[0-9a-z]{3}\\$|\\$[0-9]+(?=\\$|$)|/0x[0-9a-f]+");
    private static final Pattern LIVE_COPY = Pattern.compile("([a-z0-9_.-]+?)_live[0-9]+");
    private static final Pattern CAST = Pattern.compile("class ([\\w.$]+) cannot be cast to class ([\\w.$]+)");
    private static final Pattern OWN_CLASS = Pattern.compile("(dev\\.moon\\.hotwire\\.[\\w.$]+)");
    private static final Pattern METHOD_OWNER = Pattern.compile("([\\w.$]+)\\.([\\w$<>]+)\\(");
    private static final Pattern FIELD_OWNER = Pattern.compile("Class ([\\w.$]+) does not have");
    private static final String MIXIN_MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
    private static final List<String> OWN_WORDS = List.of("Hotwire caused this crash",
            "the game crashed after a change of Hotwire's", "ended without closing", "is off, yet its code ran",
            "the world closed with an error");

    private static volatile long lastEndNanos;

    private static volatile String lastEndKind = "";
    private static final String OWN_PACKAGE = "dev.moon.hotwire.";

    private static volatile boolean started;

    private record Doing(Throwable threads, String doing) {
        @SuppressWarnings("ReferenceEquality")
        boolean isOf(Throwable frozen) {
            return this.threads == frozen;
        }
    }
    private static volatile @Nullable Doing stuckDoing;
    private static final long AFTER_CHANGE = 60_000_000_000L;

    private record Caught(String what, long nanos, LongSupplier framesSince) {
    }

    private static volatile @Nullable Caught caught;

    private static final int DUMP_TOP = 15;

    private static final Set<String> PASSED_THROUGH = Set.of("dev.moon.hotwire.engine.CrashGuard",
            "dev.moon.hotwire.redefine.SidecarReflection");
    private static final Pattern CATCHER = Pattern.compile("\\$catch[A-Za-z]*Throw$|\\$runWhatIsLeft$");

    private static final Pattern OWN_HANDLER = Pattern.compile(
            "^(?:handler|wrapOperation|wrapWithCondition|wrapMethod|modify\\w*|redirect|localvar)\\$[a-z0-9]+\\$hotwire\\$");

    private static volatile @Nullable Throwable stuck;

    private static volatile long drawnNanos;
    private static final AtomicInteger MADE = new AtomicInteger();
    private static volatile @Nullable Setup setup;

    private record Setup(Map<String, String> tags, UnaryOperator<@Nullable String> versionOf,
            Supplier<List<String>> allMods, Consumer<String> to) {
    }

    private record Count(AtomicLong calls, long firstNanos) {
    }

    public interface Grouped {
        String getGroup();
    }

    private Telemetry() {
    }

    @SuppressWarnings("StaticAssignmentOfThrowable")
    public static void setStuck(@Nullable Throwable threads) {
        stuck = threads;
        if (threads != null) {
            stuckDoing = new Doing(threads, findDoing());
        }
        UnclosedGame.touch();
    }

    public static void noteDrawn() {
        drawnNanos = System.nanoTime();
    }

    public static void setLoadedClasses(Function<String, @Nullable Class<?>> lookup) {
        loadedClasses = lookup;
    }

    public static void setRunningClasses(Function<Class<?>, byte @Nullable []> bytes, Predicate<String> launched) {
        runningBytes = bytes;
        asLaunched = launched;
    }

    public static void install(Map<String, String> tags, UnaryOperator<@Nullable String> versionOf,
            Supplier<List<String>> allMods, Consumer<String> to) {
        setup = new Setup(Map.copyOf(tags), versionOf, allMods, to);
    }

    public static void did(String kind, Collection<String> mods, String outcome, long millis) {
        if (CHANGES.contains(kind)) {
            CHANGED.addAll(mods);
        }
        String line = (System.nanoTime() - START) / 1_000_000_000L + "s " + kind + ' ' + outcome + ' ' + millis + "ms "
                + String.join(",", mods);
        synchronized (DONE) {
            if (DONE.size() == DID) {
                DONE.removeFirst();
            }
            DONE.addLast(line);
        }
        if (WATCHED.contains(kind)) {
            UnclosedGame.touch();
        } else {
            UnclosedGame.begin();
        }
    }

    private static final ThreadLocal<Boolean> UNSENT = ThreadLocal.withInitial(() -> false);

    public static void runUnsent(Runnable logging) {
        UNSENT.set(true);
        try {
            logging.run();
        } finally {
            UNSENT.remove();
        }
    }

    private static final ThreadLocal<String> VERDICT = ThreadLocal.withInitial(() -> "");

    public static void runJudged(String verdict, Runnable logging) {
        VERDICT.set(verdict);
        try {
            logging.run();
        } finally {
            VERDICT.remove();
        }
    }

    public static void begin(Object entry, String kind, Collection<String> mods) {
        CHANGED.addAll(mods);
        UNDER_WAY.put(entry, new Begun(kind, String.join(",", mods), System.nanoTime()));

        UnclosedGame.begin();
    }

    public static void nameMods(Object entry, List<String> mods) {
        UNDER_WAY.computeIfPresent(entry, (any, begun) -> new Begun(begun.kind(), String.join(",", mods),
                begun.nanos()));
    }

    public static void end(Object entry) {
        Begun ended = UNDER_WAY.remove(entry);
        if (ended != null) {
            lastEndKind = ended.kind();
        }
        lastEndNanos = System.nanoTime();
        UnclosedGame.touch();

        UnclosedGame.writeAfter(AFTER_CHANGE / 1_000_000 + 1_000);
    }

    public static void noteStarted() {
        started = true;
    }

    static String findDoing() {
        Begun during = UNDER_WAY.values().stream().min(Comparator.comparingLong(Begun::nanos)).orElse(null);
        if (during != null) {
            return during.kind();
        }
        String last = lastEndKind;
        if (!last.isEmpty() && System.nanoTime() - lastEndNanos < AFTER_CHANGE) {
            return "after " + last;
        }
        return started ? "nothing" : "start";
    }

    static String findWhose(String where) {
        if (where.startsWith(OWN_PACKAGE)) {
            return where;
        }
        if (where.startsWith("net.minecraft.") || where.startsWith("com.mojang.")) {
            return "minecraft";
        }
        return where.isEmpty() || where.equals("org.lwjgl") ? where : "mod";
    }

    private static List<String> listUnderWay() {
        List<String> now = new ArrayList<>();
        long at = System.nanoTime();
        UNDER_WAY.values().forEach(one -> now.add(one.kind() + ' ' + (at - one.nanos()) / 1_000_000_000L + "s "
                + one.mods()));
        return now;
    }

    static @Nullable String writeUnclosed() {
        Setup now = setup;
        if (now == null) {
            return null;
        }
        String last;
        synchronized (DONE) {
            last = DONE.isEmpty() ? "" : DONE.getLast();
        }

        String[] parts = last.split(" ", 5);
        String what = parts.length < 5 ? last : (parts[1] + ' ' + parts[2] + ' ' + parts[4]).strip();

        Begun during = UNDER_WAY.values().stream().findFirst().orElse(null);

        Throwable frozen = stuck;

        long nowNanos = System.nanoTime();
        long ended = lastEndNanos;
        long drew = drawnNanos;
        boolean stands = during != null ? nowNanos - during.nanos() > STANDING : ended != 0 && drew != 0
                && nowNanos - ended < AFTER_CHANGE && nowNanos - Math.max(drew, ended) > STANDING;
        if (frozen == null && stands) {
            Standing read = standing;
            if (read == null || !Objects.equals(read.during(), during) || nowNanos - read.nanos() > STANDING) {
                read = new Standing(during, ThreadFrames.findSwitchStanding(), nowNanos);
                standing = read;
            }
            frozen = read.frames();
        }
        long since = ended == 0 ? -1 : (System.nanoTime() - ended) / 1_000_000_000L;
        boolean over = during == null && (since < 0 || since * 1_000_000_000L >= AFTER_CHANGE);

        Doing then = stuckDoing;
        boolean idle = then == null || !then.isOf(frozen) || then.doing().equals("nothing");
        if (over && (frozen == null || (idle && !hasOwnFrame(frozen)))) {
            return null;
        }
        String kind = "[Hotwire] the last game ended without closing, "
                + (during != null ? "during " + (during.kind() + ' ' + during.mods()).strip() : "after " + what);
        return write(now, "dev.moon.hotwire.telemetry.UnclosedGame", "ERROR", kind, kind, List.of(), frozen,
                during != null ? "during" : "soon after", 1,
                during != null ? 0 : Math.max(since, 0));
    }

    public static void noteCaught(String mod, Object site, Throwable thrown, LongSupplier framesSince) {
        Throwable root = thrown;
        for (int deep = 0; deep < 16 && root.getCause() != null; deep++) {
            root = root.getCause();
        }
        StackTraceElement[] frames = root.getStackTrace();
        String from = frames.length == 0 ? "" : " in " + frames[0].getClassName() + "." + frames[0].getMethodName();
        caught = new Caught(mod + " at " + site + ": " + root.getClass().getName() + from, System.nanoTime(),
                framesSince);
    }

    public static void noteGraphicsWords(String words) {
        if (setup == null) {
            return;
        }
        synchronized (GRAPHICS_SAID) {
            if (GRAPHICS_SAID.size() == GRAPHICS_LINES) {
                GRAPHICS_SAID.removeFirst();
            }
            GRAPHICS_SAID.addLast(words.length() > 400 ? words.substring(0, 400) : words);
        }
    }

    public static void noteNatives(String said) {
        if (setup == null) {
            return;
        }
        synchronized (NATIVES) {
            if (NATIVES.size() == NATIVE_LINES) {
                NATIVES.removeFirst();
            }
            NATIVES.addLast(said);
        }
    }

    public static void trail(String level, String pattern, Object @Nullable [] values) {
        if (setup == null) {
            return;
        }
        Object[] line = new Object[3 + (values == null ? 0 : values.length)];
        line[0] = level;
        line[1] = pattern;
        for (int at = 3; at < line.length; at++) {
            line[at] = keep(values[at - 3]);
        }
        synchronized (SAID) {
            if (SAID.size() == TRAIL) {
                SAID.removeFirst();
            }
            SAID.addLast(line);
        }
        UnclosedGame.touch();
    }

    private static @Nullable Object keep(@Nullable Object value) {
        if (value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Plain) {
            return value;
        }
        if (value instanceof Class<?> type) {
            return type.getName();
        }
        if (value instanceof Enum<?> named) {
            return named.name();
        }

        Iterable<?> items = value instanceof Collection<?> many ? many
                : value instanceof Object[] many ? Arrays.asList(many) : null;
        if (items == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        int count = 0;
        try {
            for (Object item : items) {
                if (++count > ITEMS) {
                    break;
                }
                Object kept = item instanceof String || item instanceof Number || item instanceof Boolean ? item
                        : item instanceof Class<?> type ? type.getName()
                        : item instanceof Enum<?> named ? named.name() : null;
                out.append(count == 1 ? "" : ", ").append(kept == null ? BLANK : kept);
            }
        } catch (RuntimeException e) {
        }
        return out.toString();
    }

    private static boolean isSafe(Setup now, String word) {
        if (WORDS.contains(word.toLowerCase(Locale.ROOT))
                || NUMBER.matcher(word).matches() || MADE_NAME.matcher(word).matches() || DOTTED.matcher(word).matches()
                || DOTTED_METHOD.matcher(word).matches() || FRAME.matcher(word).matches()
                || SLASHED.matcher(word).matches() || VERSION.matcher(word).matches() || JAR.matcher(word).matches()
                || now.versionOf().apply(word) != null) {
            return true;
        }

        Matcher handler = MOD_HANDLER.matcher(word);
        if (handler.matches() && now.versionOf().apply(handler.group(1)) != null) {
            return true;
        }

        Matcher copy = LIVE_COPY.matcher(word);
        if (copy.matches() && now.versionOf().apply(copy.group(1)) != null) {
            return true;
        }
        Matcher resource = RESOURCE.matcher(word);
        return resource.matches() && (resource.group(1).equals("minecraft") || resource.group(1).equals("c")
                || now.versionOf().apply(resource.group(1)) != null);
    }

    static @Nullable Object findSendableMessage(Throwable thrown) {
        String message = thrown.getMessage();
        boolean jvms = (thrown instanceof LinkageError && thrown.getClass().getName().startsWith("java.lang.")
                && !(thrown instanceof UnsatisfiedLinkError) && !(thrown instanceof ExceptionInInitializerError))
                || (thrown instanceof NullPointerException && message != null && isJvmNull(message))
                || (isMixins(thrown) && message != null && !FOLDER.matcher(message).find())
                || (message != null && isConstantOfFrames(message, thrown.getStackTrace()))
                || thrown instanceof ThreadFrames;
        return jvms && message != null ? new Plain(LOADER_ADDRESS.matcher(message).replaceAll("'")) : message;
    }

    static boolean isConstantOfFrames(String message, StackTraceElement[] frames) {
        if (message.indexOf(' ') < 0 || message.length() > VALUE) {
            return false;
        }
        ByteArrayOutputStream entry = new ByteArrayOutputStream();
        try {
            entry.write(1);
            new DataOutputStream(entry).writeUTF(message);
        } catch (IOException e) {
            return false;
        }
        String wanted = entry.toString(StandardCharsets.ISO_8859_1);
        ClassLoader loader = Telemetry.class.getClassLoader();
        if (loader == null) {
            return false;
        }
        for (int at = 0; at < Math.min(frames.length, CONSTANT_FRAMES); at++) {
            if (isHeldBy(loader, frames[at].getClassName().replace('.', '/') + ".class", wanted)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHeldBy(ClassLoader loader, String file, String wanted) {
        try (InputStream in = loader.getResourceAsStream(file)) {
            return in != null && new String(in.readAllBytes(), StandardCharsets.ISO_8859_1).contains(wanted);
        } catch (IOException e) {
            return false;
        }
    }

    private static String tellMessage(Setup now, Throwable thrown) {
        if (thrown.getMessage() == null) {
            return "no message";
        }
        String told = tidy(now, findSendableMessage(thrown));
        if (told.contains(BLANK)) {
            String filled = fillSentence(now, thrown.getMessage(), thrown.getStackTrace());
            return filled == null ? told : filled;
        }
        return told;
    }

    private static @Nullable String fillSentence(Setup now, String message, StackTraceElement[] frames) {
        ClassLoader loader = Telemetry.class.getClassLoader();
        if (loader == null || message.length() > VALUE) {
            return null;
        }
        String best = null;
        int most = 0;
        for (int at = 0; at < Math.min(frames.length, CONSTANT_FRAMES); at++) {
            for (String sentence : readSentences(loader, frames[at].getClassName().replace('.', '/') + ".class")) {
                String[] parts = SENTENCE_GAP.split(sentence, -1);
                int own = String.join("", parts).strip().length();
                String filled = own > most && String.join("", parts).strip().indexOf(' ') > 0
                        ? fillGaps(now, message, parts) : null;
                if (filled != null) {
                    best = filled;
                    most = own;
                }
            }
        }
        return best;
    }

    private static @Nullable String fillGaps(Setup now, String message, String[] parts) {
        if (!message.startsWith(parts[0])) {
            return null;
        }
        StringBuilder out = new StringBuilder(parts[0]);
        int at = parts[0].length();
        for (int part = 1; part < parts.length; part++) {
            boolean last = part == parts.length - 1;
            int found = last ? message.length() - parts[part].length() : message.indexOf(parts[part], at);
            if (found < at || !message.startsWith(parts[part], found)) {
                return null;
            }
            out.append(tidy(now, message.substring(at, found))).append(parts[part]);
            at = found + parts[part].length();
        }
        return at == message.length() ? out.toString() : null;
    }

    private static List<String> readSentences(ClassLoader loader, String file) {
        List<String> found = new ArrayList<>();
        try (InputStream in = loader.getResourceAsStream(file)) {
            if (in == null) {
                return found;
            }
            ClassReader reader = new ClassReader(in);
            char[] buffer = new char[reader.getMaxStringLength()];
            for (int item = 1; item < reader.getItemCount(); item++) {
                int offset = reader.getItem(item);
                if (offset > 0 && reader.readByte(offset - 1) == STRING_CONSTANT
                        && reader.readConst(item, buffer) instanceof String text && text.indexOf(' ') >= 0) {
                    found.add(text);
                }
            }
        } catch (IOException | RuntimeException e) {
            return found;
        }
        return found;
    }

    static boolean isMixins(Throwable thrown) {
        String type = thrown.getClass().getName();
        return type.startsWith("org.spongepowered.asm.mixin.") && type.contains(".throwables.");
    }

    static boolean isJvmNull(String message) {
        if (message.length() > VALUE || !JVM_NULL.matcher(message).matches()) {
            return false;
        }
        for (String word : GAPS.split(QUOTED_NAME.matcher(message).replaceAll(" ").strip(), -1)) {
            if (!NULL_WORDS.contains(word)) {
                return false;
            }
        }
        return true;
    }

    static String describeMemory() {
        Runtime runtime = Runtime.getRuntime();
        String heap = "heap " + ((runtime.totalMemory() - runtime.freeMemory()) >> 20) + " of "
                + (runtime.maxMemory() >> 20) + " MB";
        if (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean system) {
            return heap + ", machine free " + (system.getFreeMemorySize() >> 20) + " of "
                    + (system.getTotalMemorySize() >> 20) + " MB, temp disk free "
                    + (new File(System.getProperty("java.io.tmpdir")).getUsableSpace() >> 20) + " MB";
        }
        return heap;
    }

    static @Nullable String describeOwnClass(@Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            String message = String.valueOf(at.getMessage());

            Matcher owner = at instanceof NoSuchMethodError ? METHOD_OWNER.matcher(message)
                    : at instanceof NoSuchFieldError ? FIELD_OWNER.matcher(message) : null;
            Matcher named = owner != null && owner.find() ? owner
                    : at instanceof IncompatibleClassChangeError ? OWN_CLASS.matcher(message) : null;
            if (named == null || (named != owner && !named.find())) {
                continue;
            }
            String name = named.group(1);
            boolean own = name.startsWith("dev.moon.hotwire.");

            String member = at instanceof NoSuchMethodError && named == owner ? named.group(2) : null;
            try {
                Class<?> type = loadedClasses.apply(name);
                if (type == null) {
                    return name + ": not loaded";
                }
                ClassLoader loader = type.getClassLoader();
                return name + " from " + findJarName(type) + " (this from " + findJarName(Telemetry.class)
                        + "), loader " + (loader == null ? "boot" : loader.getClass().getName()) + describeCaller(at)
                        + (own ? ", fields " + java.util.Arrays.stream(type.getDeclaredFields()).limit(ITEMS)
                        .map(field -> field.getName() + ":" + field.getType().getName()).toList() : "")
                        + (member == null ? "" : ", " + describeDeclared(type, member));
            } catch (LinkageError | RuntimeException e) {
                return name + ": " + e;
            }
        }
        return null;
    }

    private static String describeDeclared(Class<?> type, String member) {
        String changed = asLaunched.test(type.getName().replace('.', '/')) ? "as launched" : "changed by Hotwire";
        byte[] bytes = runningBytes.apply(type);
        if (bytes == null) {
            return changed + ", its bytes not held";
        }
        List<String> declared = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                if (name.equals(member) && declared.size() < ITEMS) {
                    declared.add(descriptor);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return changed + ", declares " + member + " " + declared;
    }

    static @Nullable String describeChangedFrames(@Nullable Throwable thrown) {
        if (thrown == null) {
            return null;
        }
        Set<String> found = new LinkedHashSet<>();
        for (Throwable at = thrown; at != null && found.size() < ITEMS; at = at.getCause()) {
            for (StackTraceElement frame : at.getStackTrace()) {
                String type = frame.getClassName();

                if (GameReports.isRebuilt(type) || !asLaunched.test(type.replace('.', '/'))) {
                    GameReports.LastRebuild last = GameReports.findLastRebuild(type);
                    found.add(last == null ? type : type + " " + last.ids());
                }
            }
        }
        return found.isEmpty() ? "none" : String.join(", ", found);
    }

    static @Nullable String describeCast(@Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            Matcher cast = at instanceof ClassCastException ? CAST.matcher(String.valueOf(at.getMessage())) : null;
            if (cast == null || !cast.find()) {
                continue;
            }

            StackTraceElement[] frames = at.getStackTrace();
            String where = frames.length == 0 ? "" : ", at " + frames[0].getClassName() + "."
                    + frames[0].getMethodName() + " line " + frames[0].getLineNumber();
            try {
                Class<?> from = loadedClasses.apply(cast.group(1));
                Class<?> to = loadedClasses.apply(cast.group(2));
                if (from == null || to == null) {
                    return cast.group(1) + " to " + cast.group(2) + ": not both loaded" + where;
                }
                List<String> alike = new ArrayList<>();
                for (Class<?> up = from; up != null; up = up.getSuperclass()) {
                    for (Class<?> face : up.getInterfaces()) {
                        if (face.getName().equals(to.getName())) {
                            alike.add(face.getName() + " from " + findJarName(face) + (face == to ? ", the same" : ""));
                        }
                    }
                }
                return from.getName() + " from " + findJarName(from) + ", " + to.getName() + " from "
                        + findJarName(to) + ", assignable now " + to.isAssignableFrom(from)
                        + ", interfaces of its name " + alike + where;
            } catch (LinkageError | RuntimeException e) {
                return cast.group(1) + " to " + cast.group(2) + ": " + e;
            }
        }
        return null;
    }

    private static String describeCaller(Throwable thrown) {
        for (StackTraceElement frame : thrown.getStackTrace()) {
            String type = frame.getClassName();
            if (!type.startsWith("java.") && !type.startsWith("jdk.") && !type.startsWith("sun.")) {
                Class<?> caller = loadedClasses.apply(type);
                return ", called from " + type + (caller == null ? "" : " in " + findJarName(caller) + ", "
                        + (asLaunched.test(type.replace('.', '/')) ? "as launched" : "changed by Hotwire")
                        + findMergedFrom(caller, frame.getMethodName()));
            }
        }
        return "";
    }

    private static String findMergedFrom(Class<?> type, String method) {
        byte[] bytes = runningBytes.apply(type);
        if (bytes == null) {
            return "";
        }
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        List<String> mixins = new ArrayList<>();
        for (MethodNode one : node.methods) {
            if (!one.name.equals(method) || one.visibleAnnotations == null) {
                continue;
            }
            for (AnnotationNode mark : one.visibleAnnotations) {
                List<Object> values = mark.desc.equals(MIXIN_MERGED) && mark.values != null ? mark.values : List.of();
                for (int at = 0; at + 1 < values.size(); at += 2) {
                    if ("mixin".equals(values.get(at))) {
                        mixins.add(String.valueOf(values.get(at + 1)));
                    }
                }
            }
        }
        return mixins.isEmpty() ? "" : ", its " + method + " merged from " + mixins;
    }

    private static String findJarName(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            return "no code source";
        }
        String path = source.getLocation().getPath();
        return path.substring(path.lastIndexOf('/', path.length() - 2) + 1);
    }

    public record Plain(String text) {
        @Override
        public String toString() {
            return this.text;
        }
    }

    static String withoutHome(String text) {
        String out = text;
        String home = System.getProperty("user.home", "");
        if (home.length() > 3) {
            out = out.replace(home, "~").replace(home.replace('\\', '/'), "~").replace(home.replace('/', '\\'), "~");
        }
        String name = System.getProperty("user.name", "");
        return name.length() < 3 ? out : out.replace(name, "<user>");
    }

    static String tidyLine(String line) {
        Setup now = setup;
        return now == null ? "" : tidy(now, line);
    }

    private static String tidy(Setup now, @Nullable Object value) {
        if (value instanceof Plain plain) {
            String text = withoutHome(plain.text());
            return text.length() > VALUE ? text.substring(0, VALUE) : text;
        }
        Object kept = keep(value);
        if (kept == null) {
            return BLANK;
        }
        String text = kept.toString();
        if (text.length() > VALUE) {
            text = text.substring(0, VALUE);
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean blanked = false;
        for (String word : PARTS.split(text, -1)) {
            if (word.isEmpty()) {
                continue;
            }

            Matcher end = END.matcher(word);
            String core = end.find() && end.start() > 0 ? word.substring(0, end.start()) : word;
            boolean safe = isSafe(now, core) || (core.length() < word.length() && isSafe(now, word));
            if (safe || !blanked) {
                out.append(out.isEmpty() ? "" : " ").append(safe ? word : BLANK);
            }
            blanked = !safe;
        }
        return out.toString();
    }

    private static List<String> tellTrail(Setup now, List<String> mods) {
        boolean others = !mods.equals(lastMods);
        lastMods = mods;
        List<Object[]> said;
        synchronized (SAID) {
            said = List.copyOf(SAID);
        }
        List<String> told = new ArrayList<>(said.size());
        for (Object[] line : said) {
            String words = (String) line[2];
            if (words == null || (others && words.contains(BLANK))) {
                words = line[0] + " " + fill(now, (String) line[1], line, 3);
                line[2] = words;
            }
            told.add(words);
        }
        return told;
    }

    private static String fill(Setup now, String pattern, Object @Nullable [] values, int from) {
        StringBuilder out = new StringBuilder(pattern.length() + 64);
        int value = from;
        int at = 0;
        for (int hole = pattern.indexOf("{}"); hole >= 0; hole = pattern.indexOf("{}", at)) {
            out.append(pattern, at, hole).append(values != null && value < values.length
                    ? tidy(now, values[value]) : BLANK);
            value++;
            at = hole + 2;
        }
        return out.append(pattern, at, pattern.length()).toString();
    }

    static boolean isNetworkFault(@Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof SocketException || at instanceof SocketTimeoutException || at instanceof SSLException
                    || at instanceof UnknownHostException || at instanceof UnresolvedAddressException
                    || at instanceof HttpTimeoutException

                    || at instanceof Downloads.DownloadStop) {
                return true;
            }
        }
        return false;
    }

    static boolean isDiskFull(@Nullable Throwable thrown, Object @Nullable [] values, long room) {
        boolean written = false;
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof IOException && isNoRoomSaid(String.valueOf(at.getMessage()))) {
                return true;
            }
            written |= at instanceof IOException;
        }
        if (!written) {
            return false;
        }
        List<Path> files = new ArrayList<>();
        for (Object value : values == null ? new Object[0] : values) {
            if (value instanceof Path file) {
                files.add(file);
            }
        }

        if (files.isEmpty()) {
            files.add(Path.of(""));
        }
        for (Path file : files) {
            try {
                Path folder = file.toAbsolutePath();
                while (folder != null && !Files.exists(folder)) {
                    folder = folder.getParent();
                }
                if (folder != null && Files.getFileStore(folder).getUsableSpace() < room) {
                    return true;
                }
            } catch (IOException | RuntimeException e) {
            }
        }
        return false;
    }

    private static boolean isNoRoomSaid(String message) {
        return message.contains("No space left on device") || message.contains("not enough space on the disk")
                || message.contains("Disk quota exceeded");
    }

    private static boolean isNothingChanged() {
        synchronized (DONE) {
            return DONE.isEmpty() && UNDER_WAY.isEmpty();
        }
    }

    private static volatile Supplier<List<String>> addReloads = List::of;

    public static void setAddReloads(Supplier<List<String>> reloads) {
        addReloads = reloads;
    }

    private static final long FULL_DISK = 64L << 20;
    private static final List<String> STALL_WORDS = List.of("drew nothing for", "did not park", "has been held",
            "stands still");
    private static final List<String> REFUSAL_WORDS = List.of("is refused", "it goes back out",
            "failed and nothing changed", "lost patch detail", "after a restart", "the next start",
            "would not come back on", "decides afresh");

    static boolean isOurs(@Nullable String pattern, Object @Nullable [] values, @Nullable Throwable thrown) {
        return findWhyOurs(pattern, values, thrown) != null;
    }

    static @Nullable String findWhyOurs(@Nullable String pattern, Object @Nullable [] values,
            @Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at instanceof UnsupportedClassVersionError) {
                return null;
            }
        }
        if (thrown == null) {
            return "said";
        }
        if (pattern != null && OWN_WORDS.stream().anyMatch(pattern::contains)) {
            return "own word";
        }
        if (hasOwnFrame(thrown)) {
            return "own code";
        }

        if (isMissingAtLaunchToo(thrown) && !findKind(pattern, thrown).equals("refusal")) {
            return null;
        }
        if (!UNDER_WAY.isEmpty()) {
            return "during";
        }
        if (!CHANGED.isEmpty()) {
            if (values != null && !isDump(thrown)) {
                for (Object value : values) {
                    Object kept = keep(value);
                    if (kept instanceof String words
                            && PARTS.splitAsStream(words).anyMatch(CHANGED::contains)) {
                        return "changed mod";
                    }
                }
            }
            for (Throwable at = thrown; at != null; at = at.getCause()) {
                if (at instanceof LinkageError || at instanceof ClassCastException) {
                    return "link";
                }
            }
        }
        long ended = lastEndNanos;
        return ended != 0 && System.nanoTime() - ended < AFTER_CHANGE ? "soon after" : null;
    }

    private static boolean isDump(Throwable thrown) {
        return thrown.getClass().getName().endsWith(".ThreadFrames");
    }

    static boolean isMissingAtLaunchToo(Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            String message = String.valueOf(at.getMessage());
            Matcher owner = at instanceof NoSuchMethodError ? METHOD_OWNER.matcher(message)
                    : at instanceof NoSuchFieldError ? FIELD_OWNER.matcher(message) : null;
            if (owner != null && owner.find()) {
                String name = owner.group(1);
                String caller = findThrowing(at, false);
                return isGames(name) && !isGames(caller) && !caller.isEmpty() && !caller.contains("hotwire")
                        && !message.contains("$md") && loadedClasses.apply(name) != null
                        && asLaunched.test(name.replace('.', '/')) && asLaunched.test(caller.replace('.', '/'));
            }
        }
        return false;
    }

    private static boolean isGames(String className) {
        return className.startsWith("net.minecraft.") || className.startsWith("com.mojang.");
    }

    static String findThrowing(Throwable thrown, boolean method) {
        for (StackTraceElement frame : thrown.getStackTrace()) {
            if (!isJdk(frame)) {
                return method ? cutNumbers(frame.getClassName()) + "." + cutNumbers(frame.getMethodName())
                        : frame.getClassName();
            }
        }
        return "";
    }

    private static String cutNumbers(String name) {
        return MADE_NUMBERS.matcher(name).replaceAll("");
    }

    private static boolean hasOwnFrame(Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            boolean dump = isDump(at);
            StackTraceElement[] frames = Causes.getFrames(at);
            for (int index = 0; index < (dump ? Math.min(DUMP_TOP, frames.length) : frames.length); index++) {
                StackTraceElement frame = frames[index];
                if (isOwnFrame(frame.getClassName(), frame.getMethodName())) {
                    return true;
                }
            }
            if (dump) {
                break;
            }
        }
        return false;
    }

    static boolean isOwnFrame(String className, String method) {
        if (className.startsWith("dev.moon.hotwire.")) {
            return !PASSED_THROUGH.contains(className) && !className.startsWith("dev.moon.hotwire.report.")
                    && !(className.equals("dev.moon.hotwire.redefine.Linker") && method.equals("onReached"))
                    && !(className.equals("dev.moon.hotwire.concurrent.Tasks") && method.equals("runLeft"));
        }

        return OWN_HANDLER.matcher(method).find() && !CATCHER.matcher(method).find();
    }

    private static boolean isDeviceLostUnchanged(@Nullable Throwable thrown) {
        return thrown != null && Causes.isDeviceLost(thrown) && isNothingChanged();
    }

    public static void note(String logger, String level, @Nullable String pattern, Object @Nullable [] values,
            @Nullable Throwable thrown) {
        Setup now = setup;
        if (now == null || UNSENT.get() || isNetworkFault(thrown) || isDeviceLostUnchanged(thrown)
                || isDiskFull(thrown, values, FULL_DISK)
                || isGameClassMissing(thrown, Telemetry.class.getClassLoader())) {
            return;
        }
        String why = findWhyOurs(pattern, values, thrown);
        if (why == null) {
            return;
        }
        String kind = pattern == null ? "a line without a pattern" : pattern;
        Count count = COUNTS.computeIfAbsent(logger + '\n' + kind, key -> new Count(new AtomicLong(),
                System.nanoTime()));
        long calls = count.calls().incrementAndGet();
        if (!isTold(calls) || MADE.incrementAndGet() > SESSION_CAP) {
            return;
        }
        now.to().accept(write(now, logger, level, kind, pattern == null ? kind : fill(now, pattern, values, 0),
                findMods(now, values), thrown, why, calls,
                (System.nanoTime() - count.firstNanos()) / 1_000_000_000L));
    }

    static String findKind(@Nullable String pattern, @Nullable Throwable thrown) {
        String said = pattern == null ? "" : pattern;
        if (said.contains("ended without closing") || said.contains("was told to stop")) {
            return "ended";
        }
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            if (at.getClass().getName().endsWith(".ThreadFrames")) {
                return "stall";
            }
        }
        if (STALL_WORDS.stream().anyMatch(said::contains)) {
            return "stall";
        }
        return REFUSAL_WORDS.stream().anyMatch(said::contains) ? "refusal" : "fault";
    }

    static boolean isTold(long calls) {
        long at = 1;
        while (at < calls) {
            at *= 10;
        }
        return at == calls;
    }

    private static List<String> findMods(Setup now, Object @Nullable [] values) {
        List<String> mods = new ArrayList<>();
        if (values == null) {
            return mods;
        }
        for (Object value : values) {
            Object kept = keep(value);
            if (kept instanceof String words) {
                for (String id : PARTS.split(words, -1)) {
                    String version = id.isEmpty() || mods.size() >= MODS ? null : now.versionOf().apply(id);
                    if (version != null && !mods.contains(id + "@" + version)) {
                        mods.add(id + "@" + version);
                    }
                }
            }
        }
        return mods;
    }

    @SuppressWarnings("ReferenceEquality")
    private static String write(Setup now, String logger, String level, String kind, String said, List<String> mods,
            @Nullable Throwable thrown, String why, long calls, long seconds) {
        StringBuilder json = new StringBuilder(1024);
        Doing then = stuckDoing;
        String doing = then != null && then.threads() == thrown ? then.doing() : findDoing();
        json.append("{\"event_id\":\"").append(UUID.randomUUID().toString().replace("-", ""))
                .append("\",\"timestamp\":").append(System.currentTimeMillis() / 1000)
                .append(",\"platform\":\"java\",\"level\":\"").append(findKind(kind, thrown).equals("refusal")
                        ? "info" : level.equals("ERROR") ? "error" : "warning")
                .append("\",\"logger\":");
        quote(json, logger);
        json.append(",\"release\":");
        quote(json, "hotwire@" + now.tags().getOrDefault("hotwire", "unknown"));
        json.append(",\"message\":{\"formatted\":");
        quote(json, said);
        json.append("},\"fingerprint\":[");
        quote(json, logger);
        json.append(',');
        quote(json, kind);
        if (thrown != null) {
            Throwable root = thrown;
            for (int deep = 0; deep < 16 && root.getCause() != null; deep++) {
                root = root.getCause();
            }
            json.append(',');
            quote(json, root.getClass().getName());

            if (!(thrown instanceof Grouped)) {
                json.append(',');
                quote(json, findThrowing(root, true));
            }

            boolean freeze = STALL_WORDS.stream().anyMatch(kind::contains);
            String where = thrown instanceof Grouped grouped ? grouped.getGroup() : "";
            if (thrown instanceof Grouped) {
                json.append(',');
                quote(json, freeze ? findWhose(where) : where);
            }
            if (freeze && !where.startsWith(OWN_PACKAGE)) {
                json.append(',');
                quote(json, doing.replace("after ", ""));
            }
        }
        json.append("],\"tags\":{");
        now.tags().forEach((name, value) -> {
            quote(json, name);
            json.append(':');
            quote(json, value);
            json.append(',');
        });
        json.append("\"doing\":");
        quote(json, doing);
        json.append(",\"why\":");
        quote(json, why);
        String verdict = VERDICT.get();
        if (!verdict.isEmpty()) {
            json.append(",\"verdict\":");
            quote(json, verdict);
        }
        if (thrown instanceof Grouped grouped && !grouped.getGroup().isEmpty()) {
            String where = grouped.getGroup();
            json.append(",\"where\":");
            quote(json, where.length() > 200 ? where.substring(0, 200) : where);
        }
        json.append(",\"kind\":\"").append(findKind(kind, thrown)).append("\",\"flood\":\"")
                .append(calls >= 10).append("\",\"mods\":");
        quote(json, String.join(",", mods));
        json.append("},\"extra\":{\"calls\":").append(calls).append(",\"seconds\":").append(seconds)
                .append(",\"did\":");
        List<String> done;
        synchronized (DONE) {
            done = List.copyOf(DONE);
        }
        writeList(json, done);
        json.append(",\"underway\":");
        writeList(json, listUnderWay());
        json.append(",\"memory\":");
        quote(json, describeMemory());

        Caught caughtNow = caught;
        long caughtAgo = caughtNow == null ? AFTER_CHANGE : System.nanoTime() - caughtNow.nanos();
        if (caughtNow != null && caughtAgo < AFTER_CHANGE) {
            String drawn;
            try {
                drawn = caughtNow.framesSince().getAsLong() + " frames drawn since";
            } catch (RuntimeException | LinkageError e) {
                drawn = "the frames since unread";
            }
            json.append(",\"caught\":");
            quote(json, caughtNow.what() + ", " + caughtAgo / 1_000_000 + " ms ago, " + drawn);
        }

        json.append(",\"place\":\"").append(dev.moon.hotwire.report.ActionJournal.get().findPlace().name())
                .append('"');

        long drewAt = drawnNanos;
        json.append(",\"drawn\":").append(drewAt == 0 ? -1 : (System.nanoTime() - drewAt) / 1_000_000_000L);
        String own = describeOwnClass(thrown);
        if (own != null) {
            json.append(",\"link_class\":");
            quote(json, own);
        }
        String changed = describeChangedFrames(thrown);
        if (changed != null) {
            json.append(",\"changed_frames\":");
            quote(json, changed);
        }
        String cast = describeCast(thrown);
        if (cast != null) {
            json.append(",\"cast\":");
            quote(json, cast);
        }
        List<String> reloads = addReloads.get();
        if (!reloads.isEmpty()) {
            json.append(",\"add_reloads\":");
            writeList(json, reloads);
        }
        List<String> natives;
        synchronized (NATIVES) {
            natives = new ArrayList<>(NATIVES);
        }
        if (!natives.isEmpty()) {
            json.append(",\"add_natives\":");
            writeList(json, natives);
        }
        List<String> installed = now.allMods().get();
        json.append(",\"trail\":");
        writeList(json, tellTrail(now, installed));
        if (isPipelineFailure(thrown)) {
            List<String> gameSaid = new ArrayList<>();
            synchronized (GRAPHICS_SAID) {
                GRAPHICS_SAID.forEach(line -> gameSaid.add(tidy(now, line)));
            }
            json.append(",\"game_said\":");
            writeList(json, gameSaid);
        }
        json.append(",\"modlist\":");
        writeList(json, installed);
        json.append('}');
        if (thrown != null) {
            json.append(",\"exception\":{\"values\":[");
            writeThrown(json, now, thrown);
            json.append("]}");
        }
        return json.append('}').toString();
    }

    static boolean isGameClassMissing(@Nullable Throwable thrown, ClassLoader game) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            boolean missing = at instanceof NoClassDefFoundError || at instanceof ClassNotFoundException;
            if (missing && at.getMessage() != null) {
                String name = at.getMessage().replace('.', '/');
                if ((name.startsWith("net/minecraft/") || name.startsWith("com/mojang/")) && GAME_CLASS.matcher(name)
                        .matches() && !name.contains("hotwire") && !name.contains("$Anonymous")
                        && game.getResource(name + ".class") == null) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isPipelineFailure(@Nullable Throwable thrown) {
        for (Throwable at = thrown; at != null; at = at.getCause()) {
            String said = String.valueOf(at.getMessage());
            if (said.startsWith("Failed to load required") || said.endsWith("font failed to load")) {
                return true;
            }
        }
        return false;
    }

    private static void writeThrown(StringBuilder json, Setup now, Throwable thrown) {
        List<Throwable> all = new ArrayList<>();
        for (Throwable at = thrown; at != null && all.size() < 16 && !all.contains(at); at = at.getCause()) {
            all.add(at);
        }

        List<Throwable> chain = all;
        if (all.size() > CAUSES) {
            chain = new ArrayList<>(all.subList(0, CAUSES - 1));
            chain.add(all.get(all.size() - 1));
        }
        for (int cause = chain.size() - 1; cause >= 0; cause--) {
            json.append("{\"type\":");
            quote(json, chain.get(cause).getClass().getName());
            json.append(",\"value\":");
            quote(json, tellMessage(now, chain.get(cause)));
            json.append(",\"stacktrace\":{\"frames\":[");
            StackTraceElement[] frames = chain.get(cause).getStackTrace();

            if (chain.get(cause) instanceof ThreadFrames) {
                frames = dropJdkRuns(dropRepeats(frames));
            }

            int kept = Math.min(frames.length, FRAMES);
            int top = frames.length > FRAMES ? FRAMES - OUTERMOST : kept;
            for (int at = kept - 1; at >= 0; at--) {
                StackTraceElement frame = frames[at < top ? at : frames.length - (kept - at)];
                json.append("{\"module\":");
                quote(json, frame.getClassName());
                json.append(",\"function\":");
                quote(json, frame.getMethodName());

                if (frame.getLineNumber() > 0) {
                    json.append(",\"lineno\":").append(frame.getLineNumber());
                }
                json.append(at == 0 ? "}" : "},");
            }
            json.append(cause == 0 ? "]}}" : "]}},");
        }
    }

    static StackTraceElement[] dropRepeats(StackTraceElement[] frames) {
        List<StackTraceElement> kept = new ArrayList<>();
        int at = 0;
        while (at < frames.length) {
            int run = findRepeat(frames, at);
            if (run > 0) {
                at += run;
            } else {
                kept.add(frames[at++]);
            }
        }
        return kept.toArray(StackTraceElement[]::new);
    }

    static StackTraceElement[] dropJdkRuns(StackTraceElement[] frames) {
        List<StackTraceElement> sent = new ArrayList<>();
        int at = 0;
        while (at < frames.length) {
            int end = at;
            while (end < frames.length && isJdk(frames[end])) {
                end++;
            }
            if (end - at > JDK_RUN) {
                sent.add(frames[at]);
                sent.add(frames[at + 1]);
                sent.add(frames[end - 1]);
                at = end;
            } else if (end > at) {
                sent.addAll(Arrays.asList(frames).subList(at, end));
                at = end;
            } else {
                sent.add(frames[at++]);
            }
        }
        return sent.toArray(StackTraceElement[]::new);
    }

    private static boolean isJdk(StackTraceElement frame) {
        String type = frame.getClassName();
        return type.startsWith("java.") || type.startsWith("jdk.") || type.startsWith("sun.");
    }

    private static int findRepeat(StackTraceElement[] frames, int at) {
        for (int length = 1; length <= Math.min(CYCLE, at) && at + length <= frames.length; length++) {
            boolean same = true;
            for (int one = 0; one < length && same; one++) {
                StackTraceElement now = frames[at + one];
                StackTraceElement above = frames[at - length + one];
                same = now.getClassName().equals(above.getClassName())
                        && now.getMethodName().equals(above.getMethodName());
            }
            if (same) {
                return length;
            }
        }
        return 0;
    }

    static void writeList(StringBuilder json, List<String> items) {
        json.append('[');
        for (int at = 0; at < items.size(); at++) {
            if (at > 0) {
                json.append(',');
            }
            quote(json, items.get(at));
        }
        json.append(']');
    }

    private static void quote(StringBuilder json, String text) {
        json.append('"');
        for (int at = 0; at < text.length(); at++) {
            char letter = text.charAt(at);
            if (letter == '"' || letter == '\\') {
                json.append('\\').append(letter);
            } else if (letter < ' ') {
                json.append(String.format("\\u%04x", (int) letter));
            } else {
                json.append(letter);
            }
        }
        json.append('"');
    }

    @SuppressWarnings("StaticAssignmentOfThrowable")
    static void reset() {
        COUNTS.clear();
        MADE.set(0);
        synchronized (DONE) {
            DONE.clear();
        }
        synchronized (SAID) {
            SAID.clear();
        }
        lastMods = List.of();
        UnclosedGame.reset();
        UNDER_WAY.clear();
        CHANGED.clear();
        lastEndNanos = 0;
        lastEndKind = "";
        started = false;
        stuckDoing = null;
        stuck = null;
        standing = null;
        drawnNanos = 0;
        caught = null;
        setup = null;
    }
}
