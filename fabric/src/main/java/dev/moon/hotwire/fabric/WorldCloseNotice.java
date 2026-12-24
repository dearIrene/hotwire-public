package dev.moon.hotwire.fabric;

import dev.moon.hotwire.engine.HotwireEngine;
import dev.moon.hotwire.report.ActionJournal;
import dev.moon.hotwire.telemetry.UnclosedGame;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notice;
import dev.moon.hotwire.ui.notices.Notices;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WorldCloseNotice {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldCloseNotice.class);
    private static final List<String> ERROR_WORDS = List.of("exception", "error", "failed", "could not",
            "couldn't", "invalid", "unknown custom packet", "decode", "encode");

    private static final Set<String> TOLD = ConcurrentHashMap.newKeySet();

    private WorldCloseNotice() {
    }

    private static final List<String> NETWORK_WORDS = List.of("socketexception", "connection reset", "timed out",
            "timeoutexception", "broken pipe", "connection refused", "connection abort");

    static boolean isError(String reason) {
        String lower = reason.toLowerCase(Locale.ROOT);
        return ERROR_WORDS.stream().anyMatch(lower::contains) && NETWORK_WORDS.stream().noneMatch(lower::contains);
    }

    private record Threw(Throwable thrown, long nanos) {
    }

    private static final AtomicReference<@Nullable Threw> THREW = new AtomicReference<>();
    private static final long THREW_FOR_IT = 10_000_000_000L;

    public static void noteThrown(Throwable thrown) {
        THREW.set(new Threw(thrown, System.nanoTime()));
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public static void onDisconnect(String reason) {
        Threw threw = THREW.getAndSet(null);
        if (!isError(reason) || !TOLD.add(reason)) {
            return;
        }
        HotwireEngine engine = HotwireClient.findEngine();

        long since = ActionJournal.get().countSecondsSinceChange();

        if (threw != null && System.nanoTime() - threw.nanos() < THREW_FOR_IT
                && UnclosedGame.isKept() && (ActionJournal.get().isChangeUnderWay() || (since >= 0 && since < 120))) {
            LOGGER.warn("[Hotwire] the world closed with an error: {}", reason, threw.thrown());
        } else {
            LOGGER.info("[Hotwire] the world closed with an error: {}", reason);
        }
        if (engine == null) {
            return;
        }
        engine.getTasks().submit("report of a world that closed with an error",
                () -> engine.writeReport("world closed", "The world closed with an error: " + reason),
                where -> Notices.show(Notice.ofBad(Lang.get("hotwire.world_closed.title"),
                        Lang.get("hotwire.world_closed.detail", reason))));
    }
}
