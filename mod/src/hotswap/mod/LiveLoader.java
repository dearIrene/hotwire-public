package hotswap.mod;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import hotswap.agent.HotswapAgent;

/**
 * Stage 1 of the live loader. READ ONLY: it does not add anything to the game.
 *
 * For each .jar in hotswap/live-test/ it asks Forge's own code to read the jar's mods.toml
 * (the same parser Forge uses at startup) and logs the mod ID and name it finds. Forge's
 * classes are called through reflection, so this compiles without Forge's jars.
 *
 * Results go to the normal log (hotswap-agent.log and latest.log, lines starting [Hotswap]).
 */
final class LiveLoader {

    private static final String PROVIDER_NAME = "hotswap-live";

    private LiveLoader() {
    }

    /** Scans every jar in the mods folder. Does nothing if the folder is missing. */
    static void scanTestFolder(Path gameDir) {
        Path dir = gameDir.resolve("mods");
        if (!Files.isDirectory(dir)) {
            return;
        }
        waitForTitleScreen();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted()
                    .forEach(LiveLoader::scan);
        } catch (Throwable t) {
            HotswapAgent.log("Live scan: could not read " + dir + " (" + t + ")");
        }
    }

    /**
     * Forge is still loading mods when this runs at mod construction, so changing its mod list
     * then crashes the game. Wait until the title screen is up, when loading is finished.
     */
    private static void waitForTitleScreen() {
        try {
            Class<?> mc = Class.forName("net.minecraft.client.Minecraft", true, LiveLoader.class.getClassLoader());
            Object instance = null;
            for (int i = 0; i < 1200; i++) {          // up to 10 minutes
                if (instance == null) {
                    instance = mc.getMethod("m_91087_").invoke(null);
                }
                if (instance != null) {
                    java.lang.reflect.Field screen = mc.getDeclaredField("f_91080_");
                    screen.setAccessible(true);
                    if (screen.get(instance) != null) {
                        HotswapAgent.log("Live loader: title screen is up, starting the live steps.");
                        return;
                    }
                }
                Thread.sleep(500);
            }
            HotswapAgent.log("Live loader: gave up waiting for the title screen.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            HotswapAgent.log("Live loader: could not wait for the title screen (" + t + ")");
        }
    }

    /** Reads one jar with Forge's parser and logs what it finds. */
    static void scan(Path jar) {
        HotswapAgent.log("Live scan: reading " + jar.getFileName() + " ...");
        try {
            ClassLoader cl = LiveLoader.class.getClassLoader();
            Class<?> secureJarClass = Class.forName("cpw.mods.jarhandling.SecureJar", true, cl);
            Class<?> modFileClass = Class.forName("net.minecraftforge.fml.loading.moddiscovery.ModFile", true, cl);
            Class<?> parserClass = Class.forName("net.minecraftforge.fml.loading.moddiscovery.ModFileParser", true, cl);
            Class<?> providerIface = Class.forName("net.minecraftforge.forgespi.locating.IModProvider", true, cl);
            Class<?> parserIface = Class.forName("net.minecraftforge.forgespi.locating.ModFileFactory$ModFileInfoParser", true, cl);
            Class<?> modFileIface = Class.forName("net.minecraftforge.forgespi.locating.IModFile", true, cl);
            Class<?> modFileInfoIface = Class.forName("net.minecraftforge.forgespi.language.IModFileInfo", true, cl);
            Class<?> modInfoIface = Class.forName("net.minecraftforge.forgespi.language.IModInfo", true, cl);

            // 1. A secure view of the jar (Forge's own jar handling).
            Object secureJar = secureJarClass.getMethod("from", Path[].class)
                    .invoke(null, new Object[] {new Path[] {jar}});

            // 2. The mod provider: Forge only asks it a few simple questions.
            Object provider = Proxy.newProxyInstance(cl, new Class<?>[] {providerIface}, (proxy, m, args) -> {
                switch (m.getName()) {
                    case "name": return PROVIDER_NAME;
                    case "isValid": return Boolean.TRUE;
                    default: return null;     // scanFile / initArguments are not needed to read mods.toml
                }
            });

            // 3. The mods.toml parser: Forge's ModFileParser.modsTomlParser.
            Method modsToml = parserClass.getMethod("modsTomlParser", modFileIface);
            Object parser = Proxy.newProxyInstance(cl, new Class<?>[] {parserIface}, (InvocationHandler) (proxy, m, args) -> {
                if (m.getDeclaringClass() == Object.class) {
                    return m.getName().equals("toString") ? "hotswap-live-parser" : null;
                }
                return modsToml.invoke(null, args[0]);
            });

            // 4. Build the mod file and read its info.
            Object modFile = modFileClass.getConstructor(secureJarClass, providerIface, parserIface)
                    .newInstance(secureJar, provider, parser);
            Object fileInfo = modFileClass.getMethod("getModFileInfo").invoke(modFile);
            if (fileInfo == null) {
                HotswapAgent.log("Live scan: " + jar.getFileName() + " has no mods.toml that Forge can read.");
                return;
            }
            List<?> mods = (List<?>) modFileInfoIface.getMethod("getMods").invoke(fileInfo);
            Method modId = modInfoIface.getMethod("getModId");
            Method displayName = modInfoIface.getMethod("getDisplayName");
            for (Object mod : mods) {
                HotswapAgent.log("Live scan: found mod '" + modId.invoke(mod) + "' ("
                        + displayName.invoke(mod) + ") in " + jar.getFileName()
                        + ". Stage 1 only reads it; it is not loaded yet.");
            }
            if (mods.isEmpty()) {
                HotswapAgent.log("Live scan: " + jar.getFileName() + " lists no mods.");
            }
            // Stage 2b: build the module layer, then add the mod to Forge's list.
            try {
                LiveRegister.register(jar, modFile, fileInfo, mods);
            } catch (Throwable t) {
                HotswapAgent.log("Live layer failed for " + jar.getFileName() + ": " + t);
                if (t.getCause() != null) {
                    HotswapAgent.log("   cause: " + t.getCause());
                }
            }
        } catch (Throwable t) {
            HotswapAgent.log("Live scan failed for " + jar.getFileName() + ": " + t);
            Throwable cause = t.getCause();
            if (cause != null) {
                HotswapAgent.log("   cause: " + cause);
            }
        }
    }
}
