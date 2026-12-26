package dev.moon.hotwire.engine;

import dev.moon.hotwire.report.Causes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DataPackFaults {
    private static final Logger LOGGER = LoggerFactory.getLogger(DataPackFaults.class);

    private static final int SAID = 4;
    private static final Pattern FROM_PACK = Pattern.compile("from pack (\\S+)");

    private static final long THROW_NANOS = TimeUnit.SECONDS.toNanos(5);

    private static final Pattern UNKNOWN_KEY = Pattern.compile("Unknown registry key in .*\\]: ([a-z0-9_.-]+):");

    private static final long REFUSAL_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static volatile List<String> packs = List.of();

    private static volatile List<String> unknown = List.of();
    private static volatile long notedAt;
    private static volatile String loader = "";

    private static volatile @Nullable String faulted;
    private static volatile @Nullable Consumer<String> whenStopped;

    private DataPackFaults() {
    }

    public static void note(Collection<? extends Throwable> errors, String by) {
        List<String> found = new ArrayList<>();
        for (Throwable error : errors) {
            for (Throwable at : Causes.list(error)) {
                Matcher pack = FROM_PACK.matcher(String.valueOf(at.getMessage()));
                while (pack.find()) {
                    if (!found.contains(pack.group(1))) {
                        found.add(pack.group(1));
                    }
                }
            }
        }
        packs = List.copyOf(found);
        unknown = errors.stream().map(DataPackFaults::findUnknownOf).toList();
        loader = by;
        notedAt = System.nanoTime();

        LOGGER.info("[Hotwire] {} entries of the game's registries failed to load: {}", errors.size(),
                describe(errors));
    }

    private static String findUnknownOf(Throwable error) {
        for (Throwable at : Causes.list(error)) {
            Matcher key = UNKNOWN_KEY.matcher(String.valueOf(at.getMessage()));
            if (key.find()) {
                return key.group(1);
            }
        }
        return "";
    }

    public static boolean isOwnUnregistered(Collection<String> ids) {
        List<String> names = unknown;
        return System.nanoTime() - notedAt < REFUSAL_NANOS && !names.isEmpty()
                && names.stream().allMatch(ids::contains);
    }

    static List<String> describe(Collection<? extends Throwable> errors) {
        return errors.stream().limit(SAID).map(error -> Causes.list(error).stream()
                .map(at -> at.getClass().getSimpleName() + ": " + at.getMessage())
                .collect(Collectors.joining(" < "))).toList();
    }

    static @Nullable String findModOf(Throwable thrown, Predicate<String> canLeave) {
        return findModFor(mod -> canLeave.test(mod) && Causes.list(thrown).stream()
                .flatMap(at -> Arrays.stream(at.getStackTrace()))
                .anyMatch(frame -> frame.getClassName().equals(loader)));
    }

    static @Nullable String findModFor(Predicate<String> canLeave) {
        String mod = findRecentMod(canLeave);
        faulted = mod;
        return mod;
    }

    public static @Nullable String findRecentMod(Predicate<String> isMod) {
        boolean recent = System.nanoTime() - notedAt < THROW_NANOS;
        return recent ? packs.stream().filter(isMod).findFirst().orElse(null) : null;
    }

    static boolean isFaulted(String mod) {
        return mod.equals(faulted);
    }

    public static void onStopped(Consumer<String> shown) {
        whenStopped = shown;
    }

    static void tellStopped(String name) {
        packs = List.of();
        faulted = null;
        Consumer<String> shown = whenStopped;
        if (shown != null) {
            shown.accept(name);
        }
    }
}
