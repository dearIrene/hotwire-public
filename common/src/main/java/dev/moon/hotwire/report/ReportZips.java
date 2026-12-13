package dev.moon.hotwire.report;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.seam.Games;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.list.ModStatus;
import dev.moon.hotwire.ui.pages.SessionReport;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ReportZips {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReportZips.class);

    private static final String SEND_FOLDER = "Send this to Hotwire";

    private final GameReports reports;
    private final Supplier<List<ModStatus>> mods;
    private final Predicate<String> addedThisSession;
    private final GameEnvironment environment;

    public ReportZips(GameReports reports, Supplier<List<ModStatus>> mods, Predicate<String> addedThisSession,
            GameEnvironment environment) {
        this.reports = reports;
        this.mods = mods;
        this.addedThisSession = addedThisSession;
        this.environment = environment;
        environment.hashSoon();
    }

    private volatile @Nullable Path last;

    private final List<SessionReport> made = new CopyOnWriteArrayList<>();

    private @Nullable Path replaceable;

    public String write(String title, String why) {
        return this.write(title, why, List.of(), false);
    }

    public String writeAsked(String title, String why) {
        Optional<Path> crash = this.reports.findLastSessionCrashFile();
        return crash.map(file -> this.write(title, why + " The game crashed last session (" + file.getFileName()
                + "), and this report carries it.", List.of(file), true)).orElseGet(() -> this.write(title, why,
                List.of(), true));
    }

    public record CrashWords(String where, CrashBlame.Answer answer) {
        public boolean isOurs() {
            return this.answer == CrashBlame.Answer.OURS;
        }
    }

    public Optional<CrashWords> findLastSessionCrash() {
        Optional<CrashWords> words = this.findLastSessionWords();

        this.replaceable = null;
        return words;
    }

    private Optional<CrashWords> findLastSessionWords() {
        return this.reports.findLastSessionCrash().map(crash -> crash.getFileName().toString().equals(FreezeDump.FILE)
                ? new CrashWords(this.write(Lang.get("hotwire.report.file.last_freeze"), "The game froze last session,"
                        + " and its threads are in " + crash.getFileName() + ".", List.of(), false),
                        CrashBlame.Answer.OURS)
                : new CrashWords(this.write(Lang.get("hotwire.report.file.last_crash"),
                        "The game crashed last session (" + crash.getFileName() + ").", List.of(crash), false),
                        findAnswer(crash)));
    }

    public CrashWords writeForCrash(Path crash) {
        String where = this.write(Lang.get("hotwire.report.file.game_crash"),
                (crash.getFileName().toString().startsWith("disconnect-") ? "A join was cut off ("
                        : "The game crashed (") + crash.getFileName() + ").", List.of(), false);
        this.reports.markReported(crash);
        return new CrashWords(where, findAnswer(crash));
    }

    static CrashBlame.Answer findAnswer(Path crash) {
        try {
            String text = Files.readString(crash);
            int at = text.indexOf("Hotwire involved?");
            if (at < 0) {
                return CrashBlame.Answer.UNTIED;
            }
            int end = text.indexOf('\n', at);
            return CrashBlame.answerOf(text.substring(at, end < 0 ? text.length() : end));
        } catch (IOException | RuntimeException e) {
            return CrashBlame.Answer.UNTIED;
        }
    }

    private String write(String title, String why, List<Path> extra, boolean asked) {
        try {
            Path zip = this.writeZip(title, why, extra, asked);
            return Lang.get("hotwire.report.written", FabricLoader.getInstance().getGameDir().relativize(zip));
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the report could not be written", e);
            return Lang.get("hotwire.report.failed", e.getMessage());
        }
    }

    public Path writeZip(String title, String why, List<Path> extra) throws IOException {
        return this.writeZip(title, why, extra, true);
    }

    private synchronized Path writeZip(String title, String why, List<Path> extra, boolean asked)
            throws IOException {
        ActionJournal.get().note(ActionJournal.Action.REPORT, asked ? "asked" : "by itself");
        List<TidyLog.Mod> mods = new ArrayList<>();
        for (ModStatus mod : this.mods.get()) {
            mods.add(new TidyLog.Mod(mod.name(), mod.version(), !mod.on() ? TidyLog.State.OFF
                    : this.addedThisSession.test(mod.id()) ? TidyLog.State.ADDED : TidyLog.State.ON));
        }
        Path zip = this.reports.writeBundle(title, why, mods, extra, this.environment.describe());
        Path before = this.replaceable;
        if (before != null && !before.equals(zip)) {
            Files.deleteIfExists(before);
            this.made.removeIf(report -> report.file().equals(before));
            LOGGER.info("[Hotwire] {} carries {}, which it replaces", zip.getFileName(),
                    before.getFileName());
        }
        this.replaceable = asked ? null : zip;
        this.made.add(new SessionReport(System.currentTimeMillis(), title, zip));
        Path shown = putForSending(zip);
        this.last = shown;
        GameLog.LOGGER.info("[Hotwire] wrote the report {}: {}", zip.getFileName(), why);
        return shown;
    }

    private static Path putForSending(Path report) {
        Path reports = report.toAbsolutePath().getParent();
        if (reports == null || reports.getParent() == null) {
            return report;
        }
        Path sending = reports.getParent().resolve(SEND_FOLDER);
        String name = String.valueOf(report.getFileName());

        String base = name.replaceFirst("( part 1 of [0-9]+)?[.]txt$", "");
        try {
            Files.createDirectories(sending);
            try (Stream<Path> old = Files.list(sending)) {
                for (Path file : old.filter(Files::isRegularFile)
                        .filter(file -> String.valueOf(file.getFileName()).startsWith("Hotwire ")).toList()) {
                    Files.delete(file);
                }
            }
            try (Stream<Path> parts = Files.list(reports)) {
                for (Path part : parts.filter(file -> String.valueOf(file.getFileName()).startsWith(base)).toList()) {
                    Files.copy(part, sending.resolve(part.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            return sending.resolve(name);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the report could not be put in {} for sending: {}", sending, e.toString());
            return report;
        }
    }

    public List<SessionReport> listThisSession() {
        return List.copyOf(this.made);
    }

    public static void revealFile(Path zip) {
        reveal(zip);
    }

    public @Nullable Path findLast() {
        return this.last;
    }

    public void revealLast() {
        Path zip = this.last;
        if (zip != null) {
            reveal(zip);
        }
    }

    public void revealLastBeforeExit() {
        Path zip = this.last;
        Path folder = zip == null ? null : zip.toAbsolutePath().getParent();
        if (folder != null) {
            openFolderBeforeExit(folder);
        }
    }

    private static void openFolderBeforeExit(Path folder) {
        if (Flags.ONECLIENT) {
            return;
        }
        List<String> command = findOpenCommand(folder);
        try {
            new ProcessBuilder(command).start().waitFor(2, TimeUnit.SECONDS);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] {} could not open {}: {}", command.getFirst(), folder, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static List<String> findLinkCommand(String link) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", link);
        }
        return List.of(os.contains("mac") ? "open" : "xdg-open", link);
    }

    static List<String> findOpenCommand(Path folder) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", makeFileUri(folder));
        }
        return List.of(os.contains("mac") ? "open" : "xdg-open", folder.toAbsolutePath().toString());
    }

    static List<String> findShowCommand(Path file) {
        Path absolute = file.toAbsolutePath();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win") && !isSandboxed()) {
            return List.of("explorer.exe", "/select,", '"' + absolute.toString() + '"');
        }
        if (os.contains("mac") && !isSandboxed()) {
            return List.of("open", "-R", absolute.toString());
        }
        return findOpenCommand(Objects.requireNonNull(absolute.getParent()));
    }

    private static boolean isSandboxed() {
        return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .anyMatch(argument -> argument.startsWith("-javaagent:") && argument.contains("SandboxAgent"));
    }

    static String makeFileUri(Path folder) {
        String path = folder.toAbsolutePath().toString().replace(File.separatorChar, '/');
        StringBuilder uri = new StringBuilder(path.startsWith("/") ? "file://" : "file:///");
        for (byte one : path.getBytes(StandardCharsets.UTF_8)) {
            int unit = one & 0xff;
            if (unit < 0x80 && (Character.isLetterOrDigit(unit) || "/:-._~".indexOf(unit) >= 0)) {
                uri.append((char) unit);
            } else {
                uri.append('%').append(Character.toUpperCase(Character.forDigit(unit >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(unit & 0xf, 16)));
            }
        }
        return uri.toString();
    }

    private static void reveal(Path zip) {
        Path folder = zip.toAbsolutePath().getParent();
        if (folder != null) {
            Games.getNow().openFolder(folder);
        }
    }
}
