package dev.moon.hotwire.report;

import dev.moon.hotwire.redefine.HandlerGuards;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

public record CrashSection(List<Detail> details) {
    public static final String TITLE = "Hotwire";
    private static final String OWN_PACKAGE = "dev.moon.hotwire.";
    private static final String OUT_OF_MEMORY = OutOfMemoryError.class.getName();
    private static final String STACK_SPACE = "Out of stack space.";

    private static final List<String> LOAD_FAILURES = List.of("ClassFormatError", "VerifyError",
            "BootstrapMethodError");

    private static final List<String> SET_UP_FAILURES = List.of("Could not initialize class",
            "ExceptionInInitializerError");
    private static final String CAUSED_BY = "Caused by: ";
    private static final Set<String> LINK_FAILURES = Set.of("LinkageError", "VerifyError", "ClassFormatError",
            "UnsupportedClassVersionError", "BootstrapMethodError", "NoClassDefFoundError",
            "IncompatibleClassChangeError", "NoSuchMethodError", "NoSuchFieldError", "AbstractMethodError",
            "IllegalAccessError", "InstantiationError", "ClassCircularityError", "ExceptionInInitializerError");
    private static final Pattern OWN_MIXIN = Pattern.compile("from mod (hotwire[\\w-]*)");

    private static final Pattern MOD_MIXIN =
            Pattern.compile("org\\.spongepowered\\..*\\.json:[\\w.$]+ from mod ([\\w-]+)");
    private static final Pattern MIXED_CLASS = Pattern.compile("Mixin transformation of ([\\w.$]+) failed");

    private static final Pattern REFUSED_AT = Pattern.compile("VerifyError:.*?Location:\\s+([\\w/$]+)\\.",
            Pattern.DOTALL);

    private static volatile Function<String, @Nullable String> halfMade = type -> null;

    private static final Pattern MISSING = Pattern.compile(
            "Missing element ResourceKey\\[([^\\]/ ]+) / ([a-z0-9_.-]+):([^\\]]+)\\]");

    public static final String LEFT_OUT = "leaves it out";

    public static final String AT_A_START = "A start with the same mods meets the same";

    public record Detail(String name, String value) {
    }

    public CrashSection {
        details = List.copyOf(details);
    }

    public static CrashSection of(Collection<String> off, Collection<String> added, Collection<String> updated,
            Collection<String> redefined, @Nullable Report last, Function<String, String> nameOf) {
        return of(off, added, updated, redefined, last, nameOf, List.of());
    }

    public static CrashSection of(Collection<String> off, Collection<String> added, Collection<String> updated,
            Collection<String> redefined, @Nullable Report last, Function<String, String> nameOf,
            List<String> story) {
        return new CrashSection(List.of(
                new Detail("Session", story.isEmpty() ? "no switch, add or update yet" : String.join("; ", story)),
                new Detail("Mods turned off", joinNames(off, nameOf)),
                new Detail("Mods added", joinNames(added, nameOf)),
                new Detail("Mods updated", joinNames(updated, nameOf)),
                new Detail("Classes redefined", redefined.isEmpty() ? "none"
                        : redefined.size() + ": " + String.join(", ", redefined.stream().sorted().toList())),
                new Detail("Last operation", last == null ? "none" : describeLastOperation(last))));
    }

    static final String RAN_OUT = "The game ran out of memory";

    static final String LOAD_FAILED = "A class failed to load or set up";

    public static final String QUESTION = "Was Hotwire involved? ";
    private static final String OLDER_QUESTION = "Hotwire involved? ";

    public static void findHalfMadeWith(Function<String, @Nullable String> found) {
        halfMade = found;
    }

    public static boolean isCleared(String decision) {
        return findAnswer(decision).startsWith("NO");
    }

    private static String findAnswer(String decision) {
        if (decision.startsWith(QUESTION)) {
            return decision.substring(QUESTION.length());
        }
        return decision.startsWith(OLDER_QUESTION) ? decision.substring(OLDER_QUESTION.length()) : "";
    }

    private static final Pattern OWN_HANDLER = Pattern.compile(
            "^(?:handler|wrapOperation|wrapWithCondition|wrapMethod|modify\\w*|redirect|localvar)\\$[a-z0-9]+\\$hotwire\\$\\w+$");

    public static @Nullable String findOwnHandler(StackTraceElement[] trace) {
        for (StackTraceElement frame : trace) {
            String type = frame.getClassName();
            if (type.startsWith("java.") || type.startsWith("jdk.") || type.startsWith("sun.")) {
                continue;
            }
            return OWN_HANDLER.matcher(frame.getMethodName()).matches()
                    ? OWN_PACKAGE + "mixin handler " + type + "." + frame.getMethodName() : null;
        }
        return null;
    }

    public static boolean isHotwires(String decision) {
        return findAnswer(decision).startsWith("YES");
    }

    public static boolean isProven(String decision) {
        return isHotwires(decision) && decision.contains("This one is Hotwire's");
    }

    public static Detail describeTrace(Collection<String> frames, Collection<String> nearThrow,
            Collection<String> messages, Function<String, @Nullable String> rebuiltBy, Set<String> switched,
            Function<String, @Nullable String> modOf, Function<String, String> nameOf) {
        Set<String> own = new TreeSet<>();

        for (String frame : nearThrow) {
            if (frame.startsWith(OWN_PACKAGE)) {
                own.add(frame);
            }
        }
        String mixin = null;
        for (String message : messages) {
            Matcher found = OWN_MIXIN.matcher(message);
            if (found.find()) {
                mixin = found.group(1);
                break;
            }
        }

        String halfMadeRefused = mixin == null ? findHalfMadeRefusal(messages) : null;
        if (halfMadeRefused != null) {
            return new Detail("This crash", QUESTION + "NO. " + halfMadeRefused + " " + AT_A_START
                    + ": these versions of the mods do not fit each other.");
        }

        String unapplied = own.isEmpty() && mixin == null ? findModMixin(messages, MOD_MIXIN) : null;
        if (unapplied != null) {
            String into = findModMixin(messages, MIXED_CLASS);
            String what = "A mixin of " + nameOf.apply(unapplied) + " could not go into "
                    + (into == null ? "a class" : into) + " as it loaded";
            return new Detail("This crash", switched.contains(unapplied)
                    ? QUESTION + "YES. " + what + ", and that mod was switched this session. To tell whose bug: start"
                            + " the game with the mod as it is now; still crashes, the mod's; does not, Hotwire's, send"
                            + " the newest report under hotwire/reports."
                    : QUESTION + "NO. " + what + ": this version of the mod does not fit the game or its other mods,"
                            + " and a start with them meets the same. A start without the mod, or with another"
                            + " version of it, " + LEFT_OUT + ".");
        }
        Set<String> touched = new TreeSet<>();
        Set<String> callers = new TreeSet<>();
        Set<String> by = new TreeSet<>();
        Set<String> mods = new TreeSet<>();
        for (String frame : frames) {
            String line = rebuiltBy.apply(frame.replace('.', '/'));
            if (line != null) {
                (nearThrow.contains(frame) ? touched : callers).add(frame);
                by.add(line);
            }
            String mod = modOf.apply(frame);
            if (mod != null && switched.contains(mod)) {
                mods.add(nameOf.apply(mod));
            }
        }

        for (String message : messages) {
            Matcher lost = MISSING.matcher(message);
            if (!own.isEmpty() || mixin != null || !lost.find() || lost.group(2).equals("minecraft")) {
                continue;
            }
            String thing = lost.group(1) + " " + lost.group(2) + ":" + lost.group(3);
            String mod = nameOf.apply(lost.group(2));
            if (switched.contains(lost.group(2))) {
                return new Detail("This crash", QUESTION + "YES. The game looked for " + thing + " and it was"
                        + " not there, and " + mod + " was switched this session. To tell whose bug: reproduce"
                        + " without that switch; still crashes, the mod's; does not, Hotwire's, send the newest report"
                        + " under hotwire/reports.");
            }
            return new Detail("This crash", QUESTION + "NO. The game looked for " + thing + ", which " + mod
                    + " adds, and it was not there; Hotwire did not switch that mod this session. A server or a world"
                    + " without the mod, or with another version of it, " + LEFT_OUT + ".");
        }

        if (own.isEmpty() && mixin == null && messages.stream().anyMatch(one -> one.startsWith(OUT_OF_MEMORY)
                && !one.endsWith(STACK_SPACE))) {
            return new Detail("This crash", QUESTION + "UNKNOWN. " + RAN_OUT + ", and the trace"
                    + " shows only where, not what filled it. To tell: play the same way without switching; still"
                    + " runs out, not Hotwire's; does not, send the newest report under hotwire/reports.");
        }

        if (own.isEmpty() && mixin == null && HandlerGuards.ENABLED && (isAny(messages, LOAD_FAILURES)
                || (isAny(messages, SET_UP_FAILURES) && (!switched.isEmpty() || isLinkFailure(messages))))) {
            return new Detail("This crash", QUESTION + "MAYBE. " + LOAD_FAILED + ", and Hotwire"
                    + " changes classes as they load. To tell: start the game once without Hotwire; still crashes,"
                    + " not Hotwire's; does not, send the newest report under hotwire/reports.");
        }
        if (touched.isEmpty() && mods.isEmpty() && own.isEmpty() && mixin == null) {
            if (!callers.isEmpty()) {
                return new Detail("This crash", QUESTION + "MAYBE. Another mod's code threw, and no class"
                        + " near the throw was changed; classes Hotwire redefined are only further down, as callers: "
                        + String.join(", ", callers) + " (by '" + String.join("', '", by) + "'). To tell whose bug:"
                        + " reproduce without that switch; still crashes, not Hotwire's; does not, send the newest"
                        + " report under hotwire/reports.");
            }
            return new Detail("This crash", QUESTION + "NO. No class Hotwire redefined, no mod it switched"
                    + " and none of its own code is in the trace.");
        }
        StringBuilder out = new StringBuilder(QUESTION + "YES.");
        if (mixin != null) {
            out.append(" A mixin of ").append(mixin).append(" failed to apply.");
        }
        if (!own.isEmpty()) {
            out.append(" Hotwire's own code is in the trace: ").append(String.join(", ", own)).append('.');
        }
        if (touched.isEmpty() && mods.isEmpty()) {
            return new Detail("This crash", out + " This one is Hotwire's: send the newest report under"
                    + " hotwire/reports.");
        }
        if (!touched.isEmpty()) {
            out.append(" Redefined classes in the trace: ").append(String.join(", ", touched)).append(" (by '")
                    .append(String.join("', '", by)).append("').");
        }
        if (!mods.isEmpty()) {
            out.append(" Switched mods in the trace: ").append(String.join(", ", mods)).append('.');
        }
        return new Detail("This crash", out + " To tell whose bug: reproduce without that switch; still"
                + " crashes, the mod's; does not, Hotwire's, send the newest report under hotwire/reports.");
    }

    private static boolean isAny(Collection<String> messages, List<String> words) {
        return messages.stream().anyMatch(one -> words.stream().anyMatch(one::contains));
    }

    private static @Nullable String findModMixin(Collection<String> messages, Pattern pattern) {
        for (String message : messages) {
            Matcher found = pattern.matcher(message);
            if (found.find()) {
                return found.group(1);
            }
        }
        return null;
    }

    private static @Nullable String findHalfMadeRefusal(Collection<String> messages) {
        for (String message : messages) {
            Matcher refused = REFUSED_AT.matcher(message);
            String half = refused.find() ? halfMade.apply(refused.group(1)) : null;
            if (half != null) {
                return "The JVM refused the code of " + refused.group(1).replace('/', '.') + " where the game first"
                        + " used it: " + half + ", and Mixin went on without it, leaving the class half made.";
            }
        }
        return null;
    }

    private static boolean isLinkFailure(Collection<String> messages) {
        String last = messages.stream().reduce((outer, inner) -> inner).orElse("LinkageError");
        String innermost = last.startsWith(CAUSED_BY) ? last.substring(CAUSED_BY.length()) : last;
        int colon = innermost.indexOf(':');
        String type = colon < 0 ? innermost.strip() : innermost.substring(0, colon);
        return LINK_FAILURES.contains(type.substring(type.lastIndexOf('.') + 1));
    }

    private static String describeLastOperation(Report last) {
        String what = last.operation().getWords() + " " + joinNames(last.plan().order(), last::nameOf);
        if (last.plan().isRefused()) {
            return what + ", refused";
        }
        if (!last.failures().isEmpty()) {
            Report.Cause first = last.failures().getFirst().causes().getFirst();
            String message = first.message();
            return what + ", failed: " + (message == null ? first.type() : message);
        }
        return what + ", done, " + last.rebuilt().size() + " classes rebuilt, off check " + switch (last.offCheck()) {
            case Report.OffCheck.NotRun notRun -> "not run";
            case Report.OffCheck.AllOff allOff -> "passed";
            case Report.OffCheck.PartlyOff partly -> "found " + String.join(", ",
                    partly.stillLive().keySet().stream().sorted().map(last::nameOf).toList()) + " still live";
        };
    }

    private static String joinNames(Collection<String> ids, Function<String, String> nameOf) {
        return ids.isEmpty() ? "none" : String.join(", ", ids.stream().sorted().map(nameOf).toList());
    }
}
