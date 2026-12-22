package dev.moon.hotwire.fabric;

import dev.moon.hotwire.concurrent.Tasks;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.AntiCrashOffer;
import dev.moon.hotwire.engine.CrashNotice;
import dev.moon.hotwire.fabric.screen.CrashPopup;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.report.CrashBlame;
import dev.moon.hotwire.report.GameReports;
import dev.moon.hotwire.report.ReportZips;
import dev.moon.hotwire.store.OutdatedNotice;
import dev.moon.hotwire.switching.CrashPolicy;
import dev.moon.hotwire.ui.Lang;
import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.CrashReport;
import net.minecraft.ReportType;
import net.minecraft.ReportedException;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CrashReports {
    private static final Logger LOGGER = LoggerFactory.getLogger(CrashReports.class);

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss", Locale.ROOT);

    private static volatile boolean goingDown;

    private static @Nullable Runnable afterWorld;

    private static final long WORLD_SAVE_MILLIS = 30_000;

    private static final Duration CRASH_ZIP_WAIT = Duration.ofSeconds(10);

    private static final long LEAST_LEFT = 64L << 20;
    private static volatile boolean closing;

    private static volatile WeakReference<Throwable> lastReported = new WeakReference<>(null);

    private CrashReports() {
    }

    public static void noteReported(Throwable thrown) {
        lastReported = new WeakReference<>(thrown);
    }

    @SuppressWarnings({"FutureReturnValueIgnored", "ReferenceEquality"})
    static void makeForCaught(Tasks tasks, CrashPolicy.Site site, Throwable thrown) {
        if (lastReported.get() == thrown || thrown instanceof ReportedException) {
            return;
        }
        String title = switch (site) {
            case FRAME -> "Unexpected error";
            case PACKET -> "Main thread packet handler";
            case ENTITY -> "Ticking entity";
            case BLOCK_ENTITY -> "Ticking block entity";
            case PLAYER -> "Ticking player";
            case SERVER_TICK, SERVER_STATUS -> "Exception in server tick loop";
        };
        tasks.submit("the game's own report of a crash Hotwire caught", () -> {
            try {
                CrashReport.forThrowable(thrown, title);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.info("[Hotwire] the game could not make its own report of the crash caught: {}", e.toString());
                return title;
            }
            LOGGER.info("[Hotwire] made the game's own crash report ({}) for the crash caught", title);
            return title;
        });
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    static void watch(Tasks tasks, ReportZips zips) {
        CrashNotice.readAtStart();
        AntiCrashOffer.readAtStart();
        tasks.submit("report of the last session's crash", zips::findLastSessionCrash,
                where -> where.ifPresent(CrashNotice::setDue));
        GameReports.listenForCrashes(crash -> {
            if (!goingDown && !closing && Minecraft.getInstance().isSameThread()) {
                tasks.submit("report of a saved crash", () -> zips.writeForCrash(crash), words -> {
                    LOGGER.info("[Hotwire] {}", words.where());
                    CrashNotice.save(words);
                    CrashNotice.showNow(words);
                });
                return;
            }
            ReportZips.CrashWords words = writeWithin(zips, crash);
            if (words == null) {
                return;
            }
            LOGGER.info("[Hotwire] {}", words.where());
            if (closing) {
                LOGGER.info("[Hotwire] the game was closing by then: no box now and no notice at the next start");
                return;
            }
            CrashNotice.save(words);
            if (!goingDown) {
                Minecraft.getInstance().execute(() -> CrashNotice.showNow(words));
            } else if (Flags.ONECLIENT) {
                LOGGER.info("[Hotwire] the crash box is not shown in a test launch");
            } else if (!Minecraft.getInstance().isSameThread()) {
                zips.revealLastBeforeExit();
            } else {
                Runnable tell = () -> {
                    if (CrashPopup.showOnItsOwnThread(Lang.get(findTitle(words)), describe(words),
                            Lang.get("hotwire.report.show_file_now"), Lang.get("hotwire.button.close"),
                            Lang.get("hotwire.report.show_ask"))) {
                        zips.revealLastBeforeExit();
                    }
                };
                setAfterWorld(tell);
                Runtime.getRuntime().addShutdownHook(new Thread(CrashReports::tellAfterWorld, "hotwire-crash-box"));
                Thread late = new Thread(() -> {
                    try {
                        Thread.sleep(WORLD_SAVE_MILLIS);
                        tellAfterWorld();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }, "hotwire-crash-box-late");
                late.setDaemon(true);
                late.start();
            }
        });
    }

    private static boolean isNotOurs(ReportZips.CrashWords words) {
        return words.answer() == CrashBlame.Answer.NOT_OURS;
    }

    private static String findTitle(ReportZips.CrashWords words) {
        if (words.isOurs()) {
            return "hotwire.report.crash_title";
        }
        return isNotOurs(words) ? "hotwire.report.crash_not_ours_title" : "hotwire.report.crash_unsure_title";
    }

    private static String describe(ReportZips.CrashWords words) {
        String blame = "hotwire.report.crash_unsure_blame";
        if (words.isOurs()) {
            blame = "hotwire.report.crash_blame";
        } else if (isNotOurs(words)) {
            blame = "hotwire.report.crash_not_ours_blame";
        }
        String said = OutdatedNotice.addTo(Lang.get(blame)) + '\n' + '\n' + words.where();
        return isNotOurs(words) ? said : said + '\n' + Lang.get("hotwire.report.send");
    }

    public static void markClosing() {
        closing = true;
    }

    public static boolean isClosing() {
        return closing;
    }

    public static boolean isGoingDown() {
        return goingDown;
    }

    public static void markGoingDown() {
        goingDown = true;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static ReportZips.@Nullable CrashWords writeWithin(ReportZips zips, Path crash) {
        Throwable reported = lastReported.get();
        Runtime memory = Runtime.getRuntime();
        if (reported != null && Causes.hasCause(reported, OutOfMemoryError.class)
                && memory.maxMemory() - memory.totalMemory() + memory.freeMemory() < LEAST_LEFT) {
            LOGGER.info("[Hotwire] the game has no memory left to write the crash's report; the next launch writes it");
            return null;
        }
        CompletableFuture<ReportZips.CrashWords> writing = new CompletableFuture<>();
        Thread.ofPlatform().name("hotwire-crash-zip").daemon().start(() -> {
            try {
                writing.complete(zips.writeForCrash(crash));
            } catch (RuntimeException | Error e) {
                writing.completeExceptionally(e);
            }
        });
        try {
            return writing.get(CRASH_ZIP_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            LOGGER.info("[Hotwire] the crash's report was not written in {} s; the next launch writes it",
                    CRASH_ZIP_WAIT.toSeconds());
        } catch (ExecutionException e) {
            LOGGER.warn("[Hotwire] the crash's report could not be written; the next launch writes it", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    public static void tellAfterWorld() {
        Runnable tell = setAfterWorld(null);
        if (tell != null) {
            tell.run();
        }
    }

    private static synchronized @Nullable Runnable setAfterWorld(@Nullable Runnable tell) {
        Runnable before = afterWorld;
        afterWorld = tell;
        return before;
    }

    public static void saveBeforeWorld(CrashReport report, File gameDirectory) {
        if (report.getSaveFile() == null) {
            report.saveToFile(gameDirectory.toPath().resolve("crash-reports").resolve("crash-"
                    + LocalDateTime.now(ZoneId.systemDefault()).format(FILE_TIME) + "-client.txt"), ReportType.CRASH);
        }
    }
}
