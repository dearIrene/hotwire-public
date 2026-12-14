package hotswap.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * The agent that gets injected into the running game.
 *
 * What it does at this stage:
 *   1. Starts inside the game's JVM (via agentmain when attached, or premain with -javaagent).
 *   2. Opens a connection back to the companion program on 127.0.0.1.
 *   3. Sends a HELLO message describing the game it is running inside.
 *   4. Answers PING with PONG so the companion can prove the channel works both ways.
 *   5. On CHAT, shows a confirmation message in the game's chat (see ChatNotifier).
 *
 * Diagnostics: the game redirects System.out and some launchers hide it, so the agent keeps
 * two files. While the hook is being set up it writes to a temporary file the companion
 * handed it ("log=" option, base64 encoded), which the companion prints if the hook fails.
 * It also always appends to hotswap-agent.log in the game's working directory.
 *
 * This class must NOT reference any Minecraft or Forge classes directly. It is loaded by
 * the system class loader, which cannot see mod classes on modern Forge. Version specific
 * code lives in separate classes that only use reflection (ChatNotifier).
 *
 * Compiled for Java 8 so one build works with every Minecraft version.
 */
public final class HotswapAgent {

    public static final String VERSION = "0.15.1";
    private static final String TAG = "[Hotswap] ";

    /** The message shown in chat. §a is green, §r resets the colour. */
    private static final String CHAT_TEXT = "§a[Hotswap]§r Hooked successfully. Ready to load mods.";

    private static final Object LOG_LOCK = new Object();

    /** Where to write setup diagnostics for the companion. Set to null once the handshake is complete. */
    private static volatile String diagnosticFile;

    /** The one chat sender for this game, created when the agent starts. */
    private static volatile ChatNotifier sharedChat;

    private HotswapAgent() {
    }

    /** Called when the game is started with -javaagent:hotswap-agent.jar. */
    public static void premain(String args, Instrumentation inst) {
        start(args, inst, "premain");
    }

    /** Called when the companion attaches to an already running game. */
    public static void agentmain(String args, Instrumentation inst) {
        start(args, inst, "agentmain");
    }

    private static void start(String args, Instrumentation inst, String how) {
        try {
            Map<String, String> options = parseArgs(args);
            diagnosticFile = decodePath(options.get("log"));

            log("Agent " + VERSION + " loaded (" + how + ").");
            log("Java " + System.getProperty("java.version") + " / " + System.getProperty("java.vm.name")
                    + ", working directory " + System.getProperty("user.dir"));
            log("Agent class loader: " + HotswapAgent.class.getClassLoader());
            log("java.net.preferIPv6Addresses=" + System.getProperty("java.net.preferIPv6Addresses")
                    + ", java.net.preferIPv4Stack=" + System.getProperty("java.net.preferIPv4Stack"));

            // Lets code running in the game (the Forge mod) see that the agent is loaded.
            System.setProperty("hotswap.agent.version", VERSION);
            sharedChat = new ChatNotifier(inst, null);

            if (!options.containsKey("port")) {
                standalone(inst);
                return;
            }

            // Do the networking on its own thread so we never block the attach thread
            // or the game's startup.
            Thread thread = new Thread(() -> session(inst, options), "Hotswap-Session");
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((t, e) -> log("Session thread crashed: " + stackTrace(e)));
            thread.start();
            log("Session thread started.");
        } catch (Throwable t) {
            // Never let an exception escape into the game.
            log("Failed to start: " + stackTrace(t));
        }
    }

    /**
     * Mode used when the agent was injected by the Forge mod itself, with no companion program.
     * There is nobody to talk to, so it just confirms in the game chat that it is running.
     */
    private static void standalone(Instrumentation inst) {
        log("No companion given: standalone mode.");
        Thread thread = new Thread(() -> {
            try {
                // Ends the temporary setup diagnostics, the persistent log keeps going.
                diagnosticFileDone();
                ChatNotifier.Result result = sharedChat.show(CHAT_TEXT);
                log("Chat: " + result.status + (result.detail.isEmpty() ? "" : " - " + result.detail));
            } catch (Throwable t) {
                log("Standalone mode failed: " + stackTrace(t));
            }
        }, "Hotswap-Standalone");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Shows one line in the player's chat. Called by the Forge mod (through reflection, from a
     * different class loader), so it is public and takes only a String.
     *
     * @return true if the line was handed to the game; false if there is no agent chat yet or
     *         the player is not in a world
     */
    public static boolean sendChat(String text) {
        ChatNotifier chat = sharedChat;
        if (chat == null) {
            return false;
        }
        try {
            ChatNotifier.Result result = chat.show(text);
            if (result.status == ChatNotifier.Status.FAILED) {
                log("sendChat failed: " + result.detail);
            }
            return result.status == ChatNotifier.Status.SENT;
        } catch (Throwable t) {
            log("sendChat crashed: " + stackTrace(t));
            return false;
        }
    }

    /** Stops writing the temporary setup diagnostic file (the hook is up). */
    private static void diagnosticFileDone() {
        diagnosticFile = null;
    }

    /** Full path of hotswap-agent.log, for showing to the user. */
    public static String logPath() {
        return persistentLogPath();
    }

    private static void session(Instrumentation inst, Map<String, String> options) {
        int port;
        try {
            port = Integer.parseInt(options.get("port"));
        } catch (NumberFormatException e) {
            log("Invalid companion port: " + options.get("port"));
            return;
        }
        String token = options.containsKey("token") ? options.get("token") : "";
        ChatNotifier chat = sharedChat;

        try (Socket socket = new Socket()) {
            log("Connecting to the companion on 127.0.0.1:" + port + " ...");
            socket.connect(new InetSocketAddress(loopback(), port), 5000);
            log("Connected.");

            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            Writer out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);

            send(out, buildHello(inst, token));
            log("Sent HELLO, waiting for the companion's reply.");

            String line;
            while ((line = in.readLine()) != null) {
                if (line.equals("ACK")) {
                    log("Companion confirmed the connection. Hook is active.");
                    diagnosticFile = null; // handshake done, stop writing the temporary diagnostic file
                } else if (line.equals("PING")) {
                    send(out, "PONG");
                } else if (line.equals("CHAT")) {
                    ChatNotifier.Result result = chat.show(CHAT_TEXT);
                    log("Chat: " + result.status + (result.detail.isEmpty() ? "" : " - " + result.detail));
                    send(out, "CHATRESULT\t" + result.status + "\t" + clean(result.detail));
                } else if (line.equals("BYE")) {
                    break;
                } else {
                    log("Ignoring unknown message from companion: " + line);
                }
            }
        } catch (Throwable t) {
            log("Session failed: " + stackTrace(t));
            return;
        }
        log("Companion disconnected. The agent stays loaded inside the game.");
    }

    /** Always IPv4 127.0.0.1, so it cannot disagree with the companion about IPv4 vs IPv6. */
    private static InetAddress loopback() throws IOException {
        return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    }

    /** Builds a single tab separated line: HELLO key=value key=value ... */
    private static String buildHello(Instrumentation inst, String token) {
        StringBuilder sb = new StringBuilder("HELLO");
        field(sb, "token", token);
        field(sb, "agent", VERSION);
        field(sb, "pid", safeProcessId());
        field(sb, "java", System.getProperty("java.version"));
        field(sb, "vm", System.getProperty("java.vm.name"));
        field(sb, "os", System.getProperty("os.name"));
        field(sb, "logfile", persistentLogPath());

        try {
            field(sb, "redefine", String.valueOf(inst.isRedefineClassesSupported()));
            field(sb, "retransform", String.valueOf(inst.isRetransformClassesSupported()));

            // Look for well known classes among everything the JVM has loaded so far.
            // Class.forName would not work here because mod loader classes live in their
            // own class loaders on modern Forge.
            boolean minecraft = false, forge = false, neoforge = false, fabric = false;
            Class<?>[] loaded = inst.getAllLoadedClasses();
            for (Class<?> c : loaded) {
                String n = c.getName();
                if (n.equals("net.minecraft.client.Minecraft")
                        || n.equals("net.minecraft.server.MinecraftServer")) {
                    minecraft = true;
                } else if (n.startsWith("net.minecraftforge.fml.")) {
                    forge = true;
                } else if (n.startsWith("net.neoforged.fml.")) {
                    neoforge = true;
                } else if (n.startsWith("net.fabricmc.loader.")) {
                    fabric = true;
                }
            }
            field(sb, "minecraft", String.valueOf(minecraft));
            field(sb, "forge", String.valueOf(forge));
            field(sb, "neoforge", String.valueOf(neoforge));
            field(sb, "fabric", String.valueOf(fabric));
            field(sb, "classes", String.valueOf(loaded.length));
        } catch (Throwable t) {
            // Still send a HELLO so the handshake can complete; the report says what went wrong.
            log("Could not inspect the loaded classes: " + stackTrace(t));
        }
        return sb.toString();
    }

    private static void field(StringBuilder sb, String key, String value) {
        sb.append('\t').append(key).append('=').append(clean(value));
    }

    /** Keeps the protocol simple: no tabs or line breaks inside values. */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        return value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

    private static String safeProcessId() {
        try {
            // The runtime name looks like "12345@hostname".
            String name = ManagementFactory.getRuntimeMXBean().getName();
            int at = name.indexOf('@');
            return at > 0 ? name.substring(0, at) : name;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static Map<String, String> parseArgs(String args) {
        Map<String, String> map = new HashMap<>();
        if (args == null || args.isEmpty()) {
            return map;
        }
        for (String part : args.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                map.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        return map;
    }

    private static String decodePath(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        try {
            return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void send(Writer out, String line) throws IOException {
        out.write(line);
        out.write('\n');
        out.flush();
    }

    private static String stackTrace(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString().trim();
    }

    /** hotswap-agent.log in the game's working directory, or null if that is unknown. */
    private static String persistentLogPath() {
        try {
            String dir = System.getProperty("user.dir");
            return dir == null ? null : new File(dir, "hotswap-agent.log").getPath();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Writes to the game's console, to hotswap-agent.log, and (until the handshake is done)
     * to the temporary diagnostic file the companion will print on failure.
     */
    public static void log(String message) {
        String line = TAG + message;
        try {
            System.out.println(line);
        } catch (Throwable ignored) {
            // Nothing sensible to do if even the console is broken.
        }
        synchronized (LOG_LOCK) {
            appendLine(diagnosticFile, line);
            appendLine(persistentLogPath(),
                    new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + " " + line);
        }
    }

    private static void appendLine(String path, String line) {
        if (path == null) {
            return;
        }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(path, true), StandardCharsets.UTF_8)) {
            w.write(line);
            w.write(System.lineSeparator());
        } catch (Throwable ignored) {
            // The files are only a convenience.
        }
    }
}
