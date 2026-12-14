package hotswap.mod;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import hotswap.agent.HotswapAgent;

/**
 * Hooks the game it is running in, using the agent that is embedded in this very jar.
 *
 * Steps:
 *   1. Copy the embedded agent jar out of the mod jar into a temporary file.
 *   2. Start a small separate Java process (hotswap.attach.Attacher) that attaches to this
 *      game process and loads the agent. A separate process is needed because Java does not
 *      allow a process to attach to itself.
 *   3. Check that the agent really started (it sets the system property hotswap.agent.version).
 *   4. If anything went wrong, say so in the game chat and in hotswap-agent.log.
 *
 * The separate process needs a Java that contains the "jdk.attach" module. Launchers often
 * bundle a stripped down Java without it, so we try several: the game's own Java first,
 * then JAVA_HOME, then "java" on the PATH, then the usual install folders on Windows.
 * You can force one with the JVM argument -Dhotswap.java=C:\path\to\java.exe
 *
 * Compiled for Java 8, uses no Minecraft or Forge classes.
 */
final class SelfHook {

    private static final String EMBEDDED_AGENT = "hotswap-agent-embedded.bin";
    private static final int CHILD_TIMEOUT_SECONDS = 30;

    private SelfHook() {
    }

    static void run() {
        try {
            hook();
        } catch (Throwable t) {
            fail("unexpected error: " + t);
        }
    }

    private static void hook() throws Exception {
        HotswapAgent.log("Mod loaded, version " + HotswapAgent.VERSION + ". Hooking this game ...");

        if (System.getProperty("hotswap.agent.version") != null) {
            HotswapAgent.log("The agent is already loaded in this game, nothing to do.");
            return;
        }

        String pid = processId();
        Path agentJar = extractAgent();
        if (agentJar == null) {
            fail("the agent is missing from the mod jar (broken download?)");
            return;
        }

        Path diagnostics = Files.createTempFile("hotswap-agent-", ".log");
        String options = "mode=standalone;log=" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                diagnostics.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8));

        List<String> problems = new ArrayList<>();
        for (String java : candidateJavas()) {
            HotswapAgent.log("Trying to attach with: " + java);
            String error = runAttacher(java, pid, agentJar, options);
            if (error == null) {
                if (System.getProperty("hotswap.agent.version") != null) {
                    HotswapAgent.log("Hooked successfully (agent " + System.getProperty("hotswap.agent.version")
                            + "). The agent will show the chat message once you are in a world.");
                    delete(diagnostics);
                    return;
                }
                error = "the agent was loaded but did not start";
            }
            problems.add(java + " -> " + error);
            HotswapAgent.log("That did not work: " + error);
        }

        String report = readQuietly(diagnostics);
        delete(diagnostics);
        if (!report.isEmpty()) {
            HotswapAgent.log("Report written by the agent inside the game:\n" + report);
        }
        fail(problems.isEmpty() ? "no Java was found that can attach to the game"
                : "none of the " + problems.size() + " Java installs I tried could attach ("
                        + shortReason(problems.get(0)) + ")");
    }

    // ------------------------------------------------------------------
    // Running the helper process
    // ------------------------------------------------------------------

    /** Returns null on success, otherwise a short description of what went wrong. */
    private static String runAttacher(String java, String pid, Path agentJar, String options) {
        Process process;
        try {
            process = new ProcessBuilder(java, "-cp", agentJar.toString(), "hotswap.attach.Attacher",
                    pid, agentJar.toString(), options)
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            return "could not start it (" + e.getMessage() + ")";
        }

        StringBuilder output = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[4096];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    synchronized (output) {
                        output.append(new String(buffer, 0, n, StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException ignored) {
                // The process ended.
            }
        }, "Hotswap-AttacherOutput");
        reader.setDaemon(true);
        reader.start();

        try {
            if (!process.waitFor(CHILD_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "timed out after " + CHILD_TIMEOUT_SECONDS + " seconds";
            }
            reader.join(2000);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            return "interrupted";
        }

        String text;
        synchronized (output) {
            text = output.toString().trim();
        }
        if (process.exitValue() == 0) {
            return null;
        }
        return "exit code " + process.exitValue() + ": " + lastMeaningfulLine(text);
    }

    /** The helper prints a "FAIL: ..." line, or a Java error; skip noise such as "Picked up JAVA_TOOL_OPTIONS". */
    private static String lastMeaningfulLine(String text) {
        String best = "";
        for (String line : text.split("\\R")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("Picked up ")) {
                continue;
            }
            if (t.startsWith("FAIL") || t.startsWith("Error") || t.startsWith("Exception")) {
                return t;
            }
            best = t;
        }
        return best.isEmpty() ? "no output" : best;
    }

    // ------------------------------------------------------------------
    // Finding a Java that can attach
    // ------------------------------------------------------------------

    private static List<String> candidateJavas() {
        String forced = System.getProperty("hotswap.java");
        if (forced != null && !forced.trim().isEmpty()) {
            return Collections.singletonList(forced.trim());
        }

        Set<String> found = new LinkedHashSet<>();
        String exe = isWindows() ? "java.exe" : "java";

        addIfExists(found, new File(new File(System.getProperty("java.home"), "bin"), exe));

        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isEmpty()) {
            addIfExists(found, new File(new File(javaHome, "bin"), exe));
        }

        found.add("java"); // whatever the PATH says

        if (isWindows()) {
            List<File> installs = new ArrayList<>();
            for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Microsoft", "Amazon Corretto",
                    "Zulu", "BellSoft", "Semeru"}) {
                for (String base : new String[] {System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)")}) {
                    if (base == null) {
                        continue;
                    }
                    File[] children = new File(base, vendor).listFiles();
                    if (children != null) {
                        installs.addAll(Arrays.asList(children));
                    }
                }
            }
            // Full JDKs (they have javac) first, then newest name first.
            installs.sort((a, b) -> {
                boolean aj = new File(a, "bin\\javac.exe").isFile();
                boolean bj = new File(b, "bin\\javac.exe").isFile();
                if (aj != bj) {
                    return aj ? -1 : 1;
                }
                return b.getName().compareTo(a.getName());
            });
            for (File install : installs) {
                addIfExists(found, new File(new File(install, "bin"), exe));
            }
        }
        return new ArrayList<>(found);
    }

    private static void addIfExists(Set<String> set, File file) {
        if (file.isFile()) {
            set.add(file.getAbsolutePath());
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    // ------------------------------------------------------------------
    // Embedded agent
    // ------------------------------------------------------------------

    /**
     * Copies the agent jar out of this mod jar. The file stays in the temp folder for as long
     * as the game runs (the JVM keeps loading agent classes from it), so it has a fixed name
     * per version and an existing copy of the right size is simply reused.
     */
    private static Path extractAgent() throws IOException {
        byte[] data;
        try (InputStream in = openEmbedded()) {
            if (in == null) {
                return null;
            }
            data = readAll(in);
        }
        Path target = new File(System.getProperty("java.io.tmpdir"),
                "hotswap-agent-" + HotswapAgent.VERSION + ".jar").toPath();
        try {
            if (!Files.isRegularFile(target) || Files.size(target) != data.length) {
                Path temp = Files.createTempFile(target.getParent(), "hotswap-agent-", ".tmp");
                Files.write(temp, data);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // Another running game may have the file open (Windows). If it is there, use it.
            if (!Files.isRegularFile(target)) {
                throw e;
            }
        }
        return target;
    }

    private static InputStream openEmbedded() {
        InputStream in = SelfHook.class.getResourceAsStream("/" + EMBEDDED_AGENT);
        if (in == null && SelfHook.class.getClassLoader() != null) {
            in = SelfHook.class.getClassLoader().getResourceAsStream(EMBEDDED_AGENT);
        }
        return in;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // Reporting
    // ------------------------------------------------------------------

    private static void fail(String reason) {
        HotswapAgent.log("HOOK FAILED: " + reason);
        // The agent is not available, so show the problem in chat using this mod's own copy of
        // the chat code (it finds the game's classes through this mod's class loader).
        try {
            String text = "\u00a7c[Hotswap]\u00a7r Could not hook the game: " + reason
                    + ". Details: " + HotswapAgent.logPath();
            hotswap.agent.ChatNotifierAccess.show(text, SelfHook.class.getClassLoader());
        } catch (Throwable t) {
            HotswapAgent.log("Could not show the failure in chat: " + t);
        }
    }

    private static String shortReason(String problem) {
        int arrow = problem.indexOf("-> ");
        String reason = arrow >= 0 ? problem.substring(arrow + 3) : problem;
        return reason.length() > 100 ? reason.substring(0, 97) + "..." : reason;
    }

    private static String processId() {
        // The runtime name looks like "12345@hostname".
        String name = ManagementFactory.getRuntimeMXBean().getName();
        int at = name.indexOf('@');
        return at > 0 ? name.substring(0, at) : name;
    }

    private static String readQuietly(Path file) {
        try {
            return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // A leftover temp file is harmless.
        }
    }
}
