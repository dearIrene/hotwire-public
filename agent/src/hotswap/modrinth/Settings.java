package hotswap.modrinth;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Settings for the Modrinth commands, read from hotswap/config.properties in the game folder.
 * The file is created with defaults the first time a command is used, and is re-read for every
 * command, so edits apply immediately. Bad values are ignored (with a warning) rather than
 * trusted.
 */
public final class Settings {

    static final String DEFAULT_GAME_VERSION = "1.20.1";
    static final String DEFAULT_LOADER = "forge";

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._+-]{1,32}");
    // Printable ASCII only: no line breaks, so a contact cannot add extra HTTP headers.
    private static final Pattern CONTACT = Pattern.compile("[\\x20-\\x7E]{0,100}");

    public final Path gameDir;
    public final Path downloadDir;
    public final Path modsDir;
    public final String gameVersion;
    public final String loader;
    public final String contact;
    public final List<String> warnings;

    private Settings(Path gameDir, String gameVersion, String loader, String contact, List<String> warnings) {
        this.gameDir = gameDir;
        this.downloadDir = gameDir.resolve("hotswap").resolve("downloads");
        this.modsDir = gameDir.resolve("mods");
        this.gameVersion = gameVersion;
        this.loader = loader;
        this.contact = contact;
        this.warnings = warnings;
    }

    public static Settings load(Path gameDir) {
        List<String> warnings = new ArrayList<>();
        Path file = gameDir.resolve("hotswap").resolve("config.properties");
        Properties p = new Properties();

        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                p.load(in);
            } catch (IOException | IllegalArgumentException e) {
                warnings.add("Could not read hotswap/config.properties (" + e.getMessage() + "), using defaults.");
            }
        } else {
            writeTemplate(file);
        }

        String gameVersion = token(p, "game_version", DEFAULT_GAME_VERSION, warnings);
        String loader = token(p, "loader", DEFAULT_LOADER, warnings);
        String contact = p.getProperty("contact", "").trim();
        if (!CONTACT.matcher(contact).matches()) {
            warnings.add("The 'contact' setting has characters I do not allow, so I ignored it.");
            contact = "";
        }
        return new Settings(gameDir, gameVersion, loader, contact, warnings);
    }

    /** The User-Agent Modrinth asks every app to send: a unique name and version, plus optional contact. */
    public String userAgent(String modVersion) {
        return "hotswap-mod/" + modVersion + (contact.isEmpty() ? "" : " (" + contact + ")");
    }

    private static String token(Properties p, String key, String fallback, List<String> warnings) {
        String value = p.getProperty(key);
        if (value == null) {
            return fallback;
        }
        value = value.trim();
        if (!TOKEN.matcher(value).matches()) {
            warnings.add("The '" + key + "' setting is not valid ('" + value + "'), using " + fallback + ".");
            return fallback;
        }
        return value;
    }

    private static void writeTemplate(Path file) {
        String text = "# Hotswap settings. Edit and save; changes apply to the next command.\n"
                + "#\n"
                + "# Minecraft version and mod loader used when searching Modrinth.\n"
                + "game_version=" + DEFAULT_GAME_VERSION + "\n"
                + "loader=" + DEFAULT_LOADER + "\n"
                + "#\n"
                + "# Optional: an email address or website. It is sent to Modrinth in the User-Agent\n"
                + "# so they can reach you if this mod ever misbehaves. Leave empty to send nothing.\n"
                + "contact=\n";
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Not fatal: the defaults are used.
        }
    }
}
