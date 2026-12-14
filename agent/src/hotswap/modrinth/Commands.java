package hotswap.modrinth;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import hotswap.modrinth.ModrinthClient.Hit;
import hotswap.modrinth.ModrinthClient.ModrinthException;

/**
 * The chat commands:
 *
 *   !mr help              show the commands
 *   !mr search <words>    search Modrinth for mods that fit your game version and loader
 *   !mr get <name>        download a mod (and the mods it requires) into hotswap/downloads
 *
 * This class knows nothing about Minecraft or Forge. The Forge mod hands it the text the player
 * typed and a Reporter that shows lines in chat. Commands run one at a time on a background
 * thread, so the game never waits on the network.
 */
public final class Commands {

    public static final String TRIGGER = "!mr";
    private static final String PREFIX = "§b[Modrinth]§r ";
    private static final int MAX_LINE = 300;
    private static final Pattern MODRINTH_URL = Pattern.compile(
            "https?://modrinth\\.com/(?:mod|plugin|datapack|shader|resourcepack|modpack)/([A-Za-z0-9_-]{1,64})/?.*");

    private final Path gameDir;
    private final String modVersion;
    private final Function<String, ModrinthClient> clientFactory;
    private final Consumer<String> log;
    private final ExecutorService executor;

    /**
     * @param clientFactory builds the client from a User-Agent (the real one uses ModrinthClient.create)
     * @param log           where problems are recorded (the mod passes its log file)
     */
    public Commands(Path gameDir, String modVersion, Function<String, ModrinthClient> clientFactory,
            Consumer<String> log) {
        this.gameDir = gameDir;
        this.modVersion = modVersion;
        this.clientFactory = clientFactory;
        this.log = log;
        this.executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "Hotswap-Modrinth");
                t.setDaemon(true);
                return t;
            }
        });
    }

    /** True if the chat message is one of ours ("!mr" alone, or "!mr " followed by anything). */
    public static boolean isCommand(String message) {
        if (message == null) {
            return false;
        }
        String m = message.trim().toLowerCase(Locale.ROOT);
        return m.equals(TRIGGER) || m.startsWith(TRIGGER + " ");
    }

    /** Runs the command on the background thread. */
    public void handleAsync(final String message, final Reporter out) {
        executor.execute(new Runnable() {
            @Override
            public void run() {
                handle(message, out);
            }
        });
    }

    /** Runs the command on the calling thread (used by the tests). */
    void handle(String message, Reporter rawOut) {
        Reporter out = safe(rawOut);
        try {
            String rest = message.trim().substring(TRIGGER.length()).trim();
            String command = rest;
            String args = "";
            int space = rest.indexOf(' ');
            if (space >= 0) {
                command = rest.substring(0, space);
                args = rest.substring(space + 1).trim();
            }
            command = command.toLowerCase(Locale.ROOT);

            if (command.isEmpty() || command.equals("help")) {
                help(out);
                return;
            }
            Settings settings = Settings.load(gameDir);
            for (String warning : settings.warnings) {
                out.line(warning);
            }
            ModrinthClient client = clientFactory.apply(settings.userAgent(modVersion));

            if (command.equals("search")) {
                search(client, settings, args, out);
            } else if (command.equals("get") || command.equals("download")) {
                get(client, settings, args, out);
            } else {
                out.line("I do not know '" + command + "'.");
                help(out);
            }
        } catch (RuntimeException e) {
            log.accept("Modrinth command failed: " + e);
            out.line("Something went wrong: " + e);
        }
    }

    private void help(Reporter out) {
        out.line("Commands:");
        out.line("  !mr search <words>   find mods for your version");
        out.line("  !mr get <name>       download a mod and what it needs");
        out.line("<name> is the short name from the mod's page address, e.g. modrinth.com/mod/jei -> jei");
    }

    private void search(ModrinthClient client, Settings s, String query, Reporter out) {
        if (query.isEmpty()) {
            out.line("Say what to look for, for example: !mr search map");
            return;
        }
        try {
            List<Hit> hits = client.search(query, s.gameVersion, s.loader, 5);
            if (hits.isEmpty()) {
                out.line("Nothing found for \"" + query + "\" (" + s.loader + " " + s.gameVersion + ").");
                return;
            }
            out.line("Results for \"" + query + "\" (" + s.loader + " " + s.gameVersion + "):");
            int n = 1;
            for (Hit h : hits) {
                out.line(n++ + ". " + h.title + " [" + h.slug + "] - " + formatCount(h.downloads) + " downloads");
                if (h.description != null && !h.description.isEmpty()) {
                    out.line("    " + shorten(h.description, 90));
                }
            }
            out.line("Download one with: !mr get <name in [brackets]>");
        } catch (ModrinthException e) {
            out.line(e.getMessage());
        }
    }

    private void get(ModrinthClient client, Settings s, String args, Reporter out) {
        String slug = args;
        Matcher url = MODRINTH_URL.matcher(args);
        if (url.matches()) {
            slug = url.group(1);
        }
        if (slug.isEmpty() || slug.indexOf(' ') >= 0) {
            out.line("Give one mod name, for example: !mr get jei");
            return;
        }
        out.line("Looking up \"" + slug + "\" for " + s.loader + " " + s.gameVersion + " ...");
        ModDownloader downloader = new ModDownloader(client, s.gameVersion, s.loader, s.downloadDir, s.modsDir);
        if (downloader.get(slug, out)) {
            out.line("Saved in hotswap/downloads. To use it, copy it into your mods folder and restart the game"
                    + " (loading without a restart is the next feature).");
        }
    }

    // ------------------------------------------------------------------
    // Output hygiene
    // ------------------------------------------------------------------

    /**
     * Every line that reaches the chat is cleaned first: text that came from the internet must
     * not be able to inject colour codes or control characters, and nothing may be very long.
     */
    private static Reporter safe(final Reporter out) {
        return new Reporter() {
            @Override
            public void line(String text) {
                String clean = text.replace('§', ' ').replaceAll("[\\p{Cntrl}]", " ");
                out.line(PREFIX + shorten(clean, MAX_LINE));
            }
        };
    }

    private static String shorten(String s, int max) {
        String oneLine = s.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max - 3) + "...";
    }

    static String formatCount(long n) {
        if (n >= 1_000_000) {
            return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        }
        if (n >= 1_000) {
            return String.format(Locale.ROOT, "%.1fK", n / 1_000.0);
        }
        return Long.toString(n);
    }
}
