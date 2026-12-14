package hotswap.mod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import hotswap.agent.HotswapAgent;

/**
 * Turns mods on and off by moving their jars.
 *   Off  moves the jar from mods/ to hotswap/disabled/ (after the mod has been unloaded).
 *   On   moves a disabled jar back into mods/.
 *
 * Plain Java only (no Minecraft or Forge classes), so it is safe to load on servers too.
 */
final class ModToggles {
    private static final Pattern SAFE_JAR = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+() -]{0,150}\\.jar");

    private ModToggles() {
    }

    static boolean isSafeJarName(String name) {
        return name != null && SAFE_JAR.matcher(name).matches() && !name.contains("..");
    }

    static Path modsDir(Path gameDir) {
        return gameDir.resolve("mods");
    }

    static Path disabledDir(Path gameDir) {
        return gameDir.resolve("hotswap").resolve("disabled");
    }

    static List<String> disabledJars(Path gameDir) {
        List<String> names = new ArrayList<>();
        Path dir = disabledDir(gameDir);
        if (!Files.isDirectory(dir)) {
            return names;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString())
                    .filter(ModToggles::isSafeJarName)
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .forEach(names::add);
        } catch (IOException e) {
            HotswapAgent.log("Could not list " + dir + ": " + e);
        }
        return names;
    }

    /** Moves a jar from mods/ into hotswap/disabled/. Call this after the mod has been unloaded. */
    static synchronized void disable(Path gameDir, String name) throws IOException {
        if (!isSafeJarName(name)) {
            throw new IOException("that is not a jar file name I will touch");
        }
        Path from = modsDir(gameDir).resolve(name);
        if (!Files.isRegularFile(from)) {
            throw new IOException(name + " is no longer in the mods folder");
        }
        Files.createDirectories(disabledDir(gameDir));
        Files.move(from, disabledDir(gameDir).resolve(name));
    }

    /** Moves a disabled jar back into mods/. */
    static synchronized void enable(Path gameDir, String name) throws IOException {
        if (!isSafeJarName(name)) {
            throw new IOException("that is not a jar file name I will touch");
        }
        Path from = disabledDir(gameDir).resolve(name);
        Path to = modsDir(gameDir).resolve(name);
        if (!Files.isRegularFile(from)) {
            throw new IOException(name + " is no longer in hotswap/disabled");
        }
        if (Files.exists(to)) {
            throw new IOException("a file called " + name + " is already in mods");
        }
        Files.move(from, to);
    }
}
