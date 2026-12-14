package hotswap.companion;

import com.sun.tools.attach.AgentInitializationException;
import com.sun.tools.attach.AgentLoadException;
import com.sun.tools.attach.AttachNotSupportedException;
import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The companion program. It runs as its own Java process, finds the game, injects the
 * agent into it and waits for the agent to say hello.
 *
 * Usage:
 *   java -jar hotswap-companion.jar              find the game automatically and hook it
 *   java -jar hotswap-companion.jar --list       list running Java processes
 *   java -jar hotswap-companion.jar --pid 1234   hook a specific process
 *
 * Must be run with a JDK (not a plain JRE), because the Attach API ships with the JDK.
 */
public final class Main {

    private static final int DEFAULT_TIMEOUT_SECONDS = 15;

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    private static int run(String[] args) {
        String pid = null;
        Path agentJar = null;
        boolean listOnly = false;
        int timeoutSeconds = DEFAULT_TIMEOUT_SECONDS;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help":
                case "-h":
                    printHelp();
                    return 0;
                case "--list":
                    listOnly = true;
                    break;
                case "--pid":
                    if (i + 1 >= args.length) {
                        return usageError("--pid needs a process id.");
                    }
                    pid = args[++i];
                    break;
                case "--agent":
                    if (i + 1 >= args.length) {
                        return usageError("--agent needs a path to the agent jar.");
                    }
                    agentJar = Path.of(args[++i]).toAbsolutePath();
                    break;
                case "--timeout":
                    if (i + 1 >= args.length) {
                        return usageError("--timeout needs a number of seconds.");
                    }
                    try {
                        timeoutSeconds = Integer.parseInt(args[++i]);
                    } catch (NumberFormatException e) {
                        return usageError("--timeout must be a whole number.");
                    }
                    break;
                default:
                    return usageError("Unknown option: " + args[i]);
            }
        }

        List<VirtualMachineDescriptor> jvms = VirtualMachine.list();

        if (listOnly) {
            printProcesses(jvms);
            return 0;
        }

        if (pid == null) {
            pid = findGame(jvms);
            if (pid == null) {
                return 1;
            }
        }

        if (agentJar == null) {
            agentJar = defaultAgentJar();
        }
        return hook(pid, agentJar, timeoutSeconds);
    }

    // ------------------------------------------------------------------
    // Finding the game
    // ------------------------------------------------------------------

    private static String findGame(List<VirtualMachineDescriptor> jvms) {
        String myPid = String.valueOf(ProcessHandle.current().pid());
        List<VirtualMachineDescriptor> candidates = new ArrayList<>();
        for (VirtualMachineDescriptor d : jvms) {
            if (d.id().equals(myPid)) {
                continue;
            }
            if (looksLikeMinecraft(d.displayName())) {
                candidates.add(d);
            }
        }

        if (candidates.size() == 1) {
            VirtualMachineDescriptor d = candidates.get(0);
            System.out.println("Found the game: process " + d.id() + "  " + shorten(d.displayName()));
            return d.id();
        }

        if (candidates.isEmpty()) {
            System.out.println("[FAIL] Could not find a running Minecraft process.");
            System.out.println("       Start the game first, then run this again.");
            System.out.println("       If the game is running, pick its process id from this list and use --pid:");
            printProcesses(jvms);
        } else {
            System.out.println("[FAIL] More than one process looks like Minecraft. Use --pid <id> to pick one:");
            for (VirtualMachineDescriptor d : candidates) {
                System.out.println("  " + d.id() + "  " + shorten(d.displayName()));
            }
        }
        return null;
    }

    private static boolean looksLikeMinecraft(String displayName) {
        if (displayName == null) {
            return false;
        }
        String n = displayName.toLowerCase(Locale.ROOT);
        if (n.contains("hotswap-companion")) {
            return false;
        }
        return n.contains("bootstraplauncher")
                || n.contains("cpw.mods")
                || n.contains("net.minecraft")
                || n.contains("minecraftforge")
                || n.contains("neoforged")
                || n.contains("minecraft");
    }

    private static void printProcesses(List<VirtualMachineDescriptor> jvms) {
        String myPid = String.valueOf(ProcessHandle.current().pid());
        boolean any = false;
        for (VirtualMachineDescriptor d : jvms) {
            if (d.id().equals(myPid)) {
                continue; // that is this program itself
            }
            String name = d.displayName().isEmpty() ? "(no name)" : shorten(d.displayName());
            System.out.println("  " + d.id() + "  " + name);
            any = true;
        }
        if (!any) {
            System.out.println("  (no other Java processes found)");
        }
    }

    private static String shorten(String s) {
        return s.length() > 100 ? s.substring(0, 97) + "..." : s;
    }

    private static Path defaultAgentJar() {
        // The agent jar is expected to sit next to the companion jar.
        try {
            Path self = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(self) ? self : self.getParent();
            return dir.resolve("hotswap-agent.jar").toAbsolutePath();
        } catch (URISyntaxException | RuntimeException e) {
            return Path.of("hotswap-agent.jar").toAbsolutePath();
        }
    }

    // ------------------------------------------------------------------
    // Hooking
    // ------------------------------------------------------------------

    private static int hook(String pid, Path agentJar, int timeoutSeconds) {
        if (!Files.isRegularFile(agentJar)) {
            System.out.println("[FAIL] Agent jar not found: " + agentJar);
            System.out.println("       Keep hotswap-agent.jar in the same folder as hotswap-companion.jar.");
            return 1;
        }

        // The agent will connect back to this socket. The token makes sure we only trust
        // the agent we just injected, not some other program that happens to connect.
        String token = UUID.randomUUID().toString().replace("-", "");

        // The agent writes a diagnostic report into this file while it starts up. If the hook
        // fails we print it, so we can see what happened inside the game even when the game's
        // own log shows nothing.
        Path agentLog = createAgentLog();

        boolean agentSent = false;
        boolean success = false;
        try (ServerSocket server = new ServerSocket(0, 5, loopback())) {
            System.out.println("Attaching to process " + pid + " ...");

            VirtualMachine vm;
            try {
                vm = VirtualMachine.attach(pid);
            } catch (AttachNotSupportedException | IOException e) {
                return attachFailure(pid, e);
            }

            try {
                agentSent = true;
                vm.loadAgent(agentJar.toString(), buildAgentOptions(server.getLocalPort(), token, agentLog));
            } catch (AgentLoadException | AgentInitializationException e) {
                System.out.println("[FAIL] The game refused to load the agent: " + e.getMessage());
                return 1;
            } catch (IOException e) {
                System.out.println("[FAIL] Could not send the agent to the game: " + e.getMessage());
                return 1;
            } finally {
                try {
                    vm.detach();
                } catch (IOException ignored) {
                    // Nothing useful to do.
                }
            }

            System.out.println("Agent injected, waiting for it to report back ...");
            int[] rejected = {0};
            Map<String, String> info = waitForHandshake(server, token, timeoutSeconds, rejected);
            if (info == null) {
                System.out.println("[FAIL] The agent was loaded but never reported back within "
                        + timeoutSeconds + " seconds.");
                if (rejected[0] > 0) {
                    System.out.println("       Something connected " + rejected[0]
                            + " time(s) but the handshake did not complete.");
                }
                return 1;
            }

            success = true;
            printSuccess(pid, info);
            return 0;
        } catch (IOException e) {
            System.out.println("[FAIL] Network error: " + e.getMessage());
            return 1;
        } finally {
            if (success) {
                deleteQuietly(agentLog);
            } else if (agentSent) {
                printAgentLog(agentLog);
            } else {
                deleteQuietly(agentLog);
            }
        }
    }

    /** Always IPv4 127.0.0.1, so it cannot disagree with the agent about IPv4 vs IPv6. */
    private static InetAddress loopback() throws IOException {
        return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    }

    private static Path createAgentLog() {
        try {
            return Files.createTempFile("hotswap-agent-", ".log");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String buildAgentOptions(int port, String token, Path agentLog) {
        String options = "port=" + port + ";token=" + token;
        if (agentLog != null) {
            // Base64 so Windows paths with colons, backslashes or spaces survive the options string.
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    agentLog.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8));
            options += ";log=" + encoded;
        }
        return options;
    }

    private static void printAgentLog(Path agentLog) {
        String text = "";
        if (agentLog != null) {
            try {
                text = Files.readString(agentLog, StandardCharsets.UTF_8).trim();
            } catch (IOException e) {
                text = "";
            }
        }

        System.out.println();
        if (text.isEmpty()) {
            System.out.println("The agent wrote nothing to its diagnostic file, which means its code");
            System.out.println("did not start inside the game at all.");
        } else {
            System.out.println("What the agent reported from inside the game:");
            for (String line : text.split("\\R")) {
                System.out.println("  " + line);
            }
        }
        System.out.println();
        System.out.println("Please copy everything from the [FAIL] line down to here and send it to me.");
        deleteQuietly(agentLog);
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // A leftover temp file is harmless.
        }
    }

    private static int attachFailure(String pid, Exception e) {
        System.out.println("[FAIL] Could not attach to process " + pid + ": " + e.getMessage());
        System.out.println("       Common causes:");
        System.out.println("         - Run this with a JDK, not a plain JRE.");
        System.out.println("         - The game and this program must run as the same user");
        System.out.println("           (if the game runs as administrator, run this as administrator too).");
        System.out.println("         - The process id is wrong or the game has already closed.");
        return 1;
    }

    /** Accepts connections until the real agent (right token) completes the handshake. */
    private static Map<String, String> waitForHandshake(ServerSocket server, String token, int timeoutSeconds,
            int[] rejected) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (true) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMs <= 0) {
                return null;
            }
            server.setSoTimeout((int) remainingMs);

            Socket socket;
            try {
                socket = server.accept();
            } catch (SocketTimeoutException e) {
                return null;
            }

            try (Socket s = socket) {
                Map<String, String> info = handshake(s, token);
                if (info != null) {
                    return info;
                }
                rejected[0]++;
            } catch (IOException e) {
                // A broken or unrelated connection, keep waiting for the real one.
                rejected[0]++;
            }
        }
    }

    private static Map<String, String> handshake(Socket socket, String token) throws IOException {
        socket.setSoTimeout(5000);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        Writer out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);

        String hello = in.readLine();
        if (hello == null || !hello.startsWith("HELLO")) {
            return null;
        }
        Map<String, String> info = parseFields(hello);
        if (!token.equals(info.get("token"))) {
            return null;
        }

        send(out, "ACK");
        send(out, "PING");
        String pong = in.readLine();
        if (!"PONG".equals(pong)) {
            return null;
        }

        // Ask the agent to show the confirmation message in the game's chat. The hook already
        // works at this point, so a problem with the chat must not fail the whole handshake.
        send(out, "CHAT");
        socket.setSoTimeout(10000);
        try {
            String chat = in.readLine();
            if (chat != null && chat.startsWith("CHATRESULT")) {
                String[] parts = chat.split("\t", 3);
                if (parts.length >= 2) {
                    info.put("chat", parts[1]);
                }
                if (parts.length >= 3) {
                    info.put("chatDetail", parts[2]);
                }
            }
        } catch (SocketTimeoutException e) {
            info.put("chat", "NOANSWER");
        }

        send(out, "BYE");
        return info;
    }

    private static Map<String, String> parseFields(String line) {
        Map<String, String> map = new HashMap<>();
        String[] parts = line.split("\t");
        for (int i = 1; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            if (eq > 0) {
                map.put(parts[i].substring(0, eq), parts[i].substring(eq + 1));
            }
        }
        return map;
    }

    private static void send(Writer out, String line) throws IOException {
        out.write(line);
        out.write('\n');
        out.flush();
    }

    // ------------------------------------------------------------------
    // Output
    // ------------------------------------------------------------------

    private static void printSuccess(String pid, Map<String, String> info) {
        System.out.println();
        System.out.println("[OK] Hooked successfully into process " + pid + ".");
        System.out.println("     Game:    " + describeGame(info));
        System.out.println("     Java:    " + info.get("java") + " (" + info.get("vm") + ")");
        System.out.println("     System:  " + info.get("os"));
        System.out.println("     Class redefinition supported: " + yesNo(info.get("redefine")));
        System.out.println("     Two way connection test (PING/PONG): passed");
        String chat = info.get("chat");
        if (chat != null) {
            System.out.println("     In-game chat message: " + describeChat(chat, info.get("chatDetail")));
        }
        String logFile = info.get("logfile");
        if (logFile != null && !logFile.isEmpty()) {
            System.out.println("     Agent log file: " + logFile);
        }
        System.out.println();
        System.out.println("The agent is now running inside the game. Depending on your launcher it may");
        System.out.println("also print lines starting with [Hotswap] in the game's console or log, but");
        System.out.println("this message is the proof that the hook works.");

        if (!"true".equals(info.get("minecraft"))) {
            System.out.println();
            System.out.println("Note: no Minecraft classes were loaded in this process yet. If the game is");
            System.out.println("still starting up that is normal. If this is not Minecraft, check the --pid.");
        }
    }

    private static String describeGame(Map<String, String> info) {
        String loader;
        if ("true".equals(info.get("neoforge"))) {
            loader = "NeoForge";
        } else if ("true".equals(info.get("forge"))) {
            loader = "Forge";
        } else if ("true".equals(info.get("fabric"))) {
            loader = "Fabric";
        } else {
            loader = "no mod loader detected";
        }
        String mc = "true".equals(info.get("minecraft")) ? "Minecraft" : "Minecraft not detected yet";
        return mc + " (" + loader + ")";
    }

    private static String describeChat(String status, String detail) {
        String extra = (detail == null || detail.isEmpty()) ? "" : " (" + detail + ")";
        switch (status) {
            case "SENT":
                return "sent, look in your chat window" + extra;
            case "PENDING":
                return "you have not joined a world yet. It will appear in your chat as soon as you"
                        + " join one (the agent waits up to 10 minutes).";
            case "FAILED":
                return "could not be sent: " + (detail == null ? "unknown reason" : detail);
            default:
                return "no answer from the game";
        }
    }

    private static String yesNo(String value) {
        return "true".equals(value) ? "yes" : "no";
    }

    private static int usageError(String message) {
        System.out.println(message);
        System.out.println();
        printHelp();
        return 2;
    }

    private static void printHelp() {
        System.out.println("Hotswap companion");
        System.out.println();
        System.out.println("  java -jar hotswap-companion.jar             find the game and hook it");
        System.out.println("  java -jar hotswap-companion.jar --list      list running Java processes");
        System.out.println("  java -jar hotswap-companion.jar --pid 1234  hook a specific process");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --agent <path>     path to hotswap-agent.jar (default: next to this jar)");
        System.out.println("  --timeout <secs>   how long to wait for the agent (default "
                + DEFAULT_TIMEOUT_SECONDS + ")");
    }
}
