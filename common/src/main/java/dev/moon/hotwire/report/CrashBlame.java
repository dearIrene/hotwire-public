package dev.moon.hotwire.report;

import dev.moon.hotwire.classfile.GameNames;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public final class CrashBlame {
    private static final String QUESTION = CrashSection.QUESTION;

    static final long RIGHT_AFTER_SECONDS = 60;
    private static final String SEND = " This one is Hotwire's: send the newest report under hotwire/reports.";
    private static final String TELL = " To tell whose bug: play the same way without switching; still crashes, the"
            + " mod's; does not, Hotwire's, send the newest report under hotwire/reports.";

    static final String ONLY_AFTER = "If it only ever comes after switching, send the newest report under"
            + " hotwire/reports.";

    private CrashBlame() {
    }

    private static final String THREW_IT = " It was thrown by the own code of ";
    private static final Set<String> NOT_A_MODS = Set.of("minecraft", "java", "fabricloader");

    static CrashSection.Detail withThrower(CrashSection.Detail trace, StackTraceElement[] thrown,
            Function<String, @Nullable String> modOf, Function<String, String> nameOf) {
        if (!CrashSection.isCleared(trace.value())) {
            return trace;
        }
        for (StackTraceElement frame : thrown) {
            if (GameNames.isGame(frame.getClassName())) {
                return trace;
            }
            String mod = modOf.apply(frame.getClassName());
            if (mod != null && !NOT_A_MODS.contains(mod)) {
                return new CrashSection.Detail(trace.name(), trace.value() + THREW_IT + nameOf.apply(mod) + ".");
            }
        }
        return trace;
    }

    private static final int MOST_SAID = 300;

    public enum Answer { OURS, TIED, UNTIED, NOT_OURS }

    public record Session(@Nullable String underWay, boolean fullBefore, @Nullable String proof, List<String> ties,
            String lastChange, long sinceChange, boolean caughtEarlier, @Nullable String caughtBefore) {
        public static final Session NONE = new Session(null, false, null, List.of(), "", -1, false, null);

        public Session {
            ties = List.copyOf(ties);
        }
    }

    public static String describeFirst(String name, String site, Throwable thrown) {
        Throwable deepest = thrown;
        int depth = 0;
        for (Throwable cause = thrown.getCause(); cause != null && depth < 32; cause = cause.getCause()) {
            deepest = cause;
            depth++;
        }
        String said = name + " threw at " + site + ": " + cut(String.valueOf(thrown));
        return depth == 0 ? said : said + "; at its root " + cut(String.valueOf(deepest));
    }

    private static String cut(String line) {
        String first = line.lines().findFirst().orElse("");
        return first.length() <= MOST_SAID ? first : first.substring(0, MOST_SAID) + "...";
    }

    public static CrashSection.Detail withFirst(CrashSection.Detail decided, String what) {
        return what.isEmpty() ? decided
                : new CrashSection.Detail(decided.name(), decided.value() + " The first crash: " + what);
    }

    public static Answer answerOf(String decision) {
        if (decision.contains(ONLY_AFTER)) {
            return Answer.UNTIED;
        }
        if (CrashSection.isProven(decision)) {
            return Answer.OURS;
        }
        if (CrashSection.isHotwires(decision)) {
            return Answer.TIED;
        }
        return CrashSection.isCleared(decision) ? Answer.NOT_OURS : Answer.UNTIED;
    }

    public static CrashSection.Detail decide(CrashSection.Detail trace, Session session) {
        String said = trace.value();
        if (CrashSection.isProven(said)) {
            return trace;
        }

        if (said.contains(CrashSection.AT_A_START)) {
            return trace;
        }
        if (session.proof() != null) {
            return new CrashSection.Detail(trace.name(), QUESTION + "YES. " + session.proof() + "." + SEND);
        }
        if (session.underWay() != null && session.fullBefore() && said.contains(CrashSection.RAN_OUT)) {
            return new CrashSection.Detail(trace.name(), QUESTION + "UNKNOWN. " + CrashSection.RAN_OUT + ", and its"
                    + " memory was already nearly full before Hotwire began to switch (" + session.underWay() + ")."
                    + " What filled it is not in the trace. More memory for the game may help.");
        }
        if (session.underWay() != null) {
            return new CrashSection.Detail(trace.name(), QUESTION + "YES. The game crashed while Hotwire was"
                    + " switching (" + session.underWay() + ")." + SEND);
        }

        if (session.caughtBefore() != null) {
            String first = session.caughtBefore();
            return new CrashSection.Detail(trace.name(), switch (answerOf(first)) {
                case OURS -> QUESTION + "YES. It follows a crash Hotwire kept the game through a moment"
                        + " before, and that one was Hotwire's." + SEND;
                case TIED -> QUESTION + "YES. It follows a crash Hotwire kept the game through a moment"
                        + " before, which a change of Hotwire's was on the path of." + TELL;
                case UNTIED -> QUESTION + "MAYBE. It follows a crash Hotwire kept the game through a moment"
                        + " before; of that one: " + first.substring(first.indexOf('.') + 1).strip();
                case NOT_OURS -> QUESTION + "NO. It follows a crash Hotwire kept the game through a moment"
                        + " before, in a session Hotwire had changed nothing in: the same crash, going on.";
            });
        }
        if (CrashSection.isHotwires(said)) {
            return trace;
        }
        if (said.contains(CrashSection.LEFT_OUT)) {
            return trace;
        }
        boolean changed = !session.lastChange().isEmpty() || session.caughtEarlier();
        if (!session.ties().isEmpty()) {
            return new CrashSection.Detail(trace.name(), QUESTION + "YES. " + String.join("; ", session.ties())
                    + "." + TELL);
        }
        if (!changed && said.contains(CrashSection.RAN_OUT)) {
            return new CrashSection.Detail(trace.name(), QUESTION + "UNKNOWN. " + CrashSection.RAN_OUT + ", and Hotwire"
                    + " changed nothing this session. What filled the memory is not in the trace.");
        }
        boolean rightAfter = !session.lastChange().isEmpty() && session.sinceChange() <= RIGHT_AFTER_SECONDS;

        boolean brokenByIt = rightAfter && said.contains(CrashSection.LOAD_FAILED);
        if (!changed || (!brokenByIt && !CrashSection.isCleared(said) && !said.contains("only further down, as callers"))) {
            return trace;
        }
        String last = session.lastChange().isEmpty() ? "it kept the game through a crash"
                : "'" + session.lastChange() + "' ended " + session.sinceChange() + " s before";
        if (rightAfter) {
            return new CrashSection.Detail(trace.name(), QUESTION + "YES. The game crashed right after a"
                    + " change of Hotwire's: " + last + "." + TELL);
        }

        if (CrashSection.isCleared(said) && said.contains(THREW_IT) && !session.caughtEarlier()) {
            return new CrashSection.Detail(trace.name(), QUESTION + "NO. Nothing Hotwire changed is in this crash ("
                    + last + ")." + said.substring(said.indexOf(THREW_IT)) + " " + ONLY_AFTER);
        }
        return new CrashSection.Detail(trace.name(), QUESTION + "MAYBE. Hotwire changed the game this session ("
                + last + "), and nothing it changed is in this crash. To tell: play the same way without switching;"
                + " still crashes, not Hotwire's; does not, send the newest report under hotwire/reports.");
    }
}
