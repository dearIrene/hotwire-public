package hotswap.mod;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import hotswap.agent.HotswapAgent;

/**
 * Stage 2a of the live loader. Builds a separate Java module layer for one mod jar,
 * finds its @Mod class and loads that class. It does NOT create a mod instance and does NOT
 * change Forge's mod list, so the game behaves the same afterwards.
 *
 * Written against reflection and compiled for Java 8, so the mod still builds the same way.
 * At runtime the game uses Java 17.
 */
final class LiveLayer {

    private static final String MOD_DESCRIPTOR = "Lnet/minecraftforge/fml/common/Mod;";

    private LiveLayer() {
    }

    /** Returns {ModuleLayer, @Mod class name}, or null if nothing can be loaded. */
    static Object[] buildLayer(Path jar, String wantedName) throws Throwable {
        String className = findModClass(jar);
        if (className == null) {
            HotswapAgent.log("Live layer: no class in " + jar.getFileName()
                    + " uses @Mod, so there is nothing to load.");
            return null;
        }

        ClassLoader cl = LiveLayer.class.getClassLoader();
        Class<?> layerC = Class.forName("java.lang.ModuleLayer");
        Class<?> configC = Class.forName("java.lang.module.Configuration");
        Class<?> finderC = Class.forName("java.lang.module.ModuleFinder");
        Class<?> refC = Class.forName("java.lang.module.ModuleReference");
        Class<?> descC = Class.forName("java.lang.module.ModuleDescriptor");
        Class<?> moduleC = Class.forName("java.lang.Module");
        Class<?> controllerC = Class.forName("java.lang.ModuleLayer$Controller");

        // The layer the hotswap mod itself is in (Forge's game layer). Falls back to the boot layer.
        Object hostModule = Class.class.getMethod("getModule").invoke(LiveLayer.class);
        Object parent = moduleC.getMethod("getLayer").invoke(hostModule);
        if (parent == null) {
            parent = layerC.getMethod("boot").invoke(null);
        }
        Object parentConfig = layerC.getMethod("configuration").invoke(parent);

        // 0. Forge looks the module up by the name it reports. Make the automatic module use that name
        //    by building the layer from a copy whose file name is that name (automatic names come from file names).
        // Always work on a copy, so the user's own jar is never rewritten.
        String copyName = (wantedName != null && wantedName.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*"))
                ? wantedName : jar.getFileName().toString().replaceAll("\\.jar$", "");
        Path dir = Paths.get(System.getProperty("user.dir")).resolve("hotswap").resolve("layer-copies")
                .resolve(String.valueOf(System.nanoTime()));
        Files.createDirectories(dir);
        Path source = dir.resolve(copyName + ".jar");
        Files.copy(jar, source, StandardCopyOption.REPLACE_EXISTING);

        // Forge rewrites event classes when it loads a mod. Do the same to this copy, so the mod's events work.
        try {
            LiveEventFix.rewriteJar(source, LiveLayer.class.getClassLoader());
        } catch (Throwable t) {
            HotswapAgent.log("Live events: could not rewrite event classes (" + t + ")");
        }

        // 1. Find the module inside the jar.
        Object finder = finderC.getMethod("of", Path[].class).invoke(null, (Object) new Path[] {source});
        Set<?> refs = (Set<?>) finderC.getMethod("findAll").invoke(finder);
        if (refs.isEmpty()) {
            HotswapAgent.log("Live layer: " + jar.getFileName() + " has no module.");
            return null;
        }
        Object ref = refs.iterator().next();
        Object desc = refC.getMethod("descriptor").invoke(ref);
        String moduleName = (String) descC.getMethod("name").invoke(desc);

        // 2. Resolve it on top of the parent layer.
        Object emptyFinder = finderC.getMethod("of", Path[].class).invoke(null, (Object) new Path[0]);
        List<Object> parents = new ArrayList<Object>();
        parents.add(parentConfig);
        List<String> roots = new ArrayList<String>();
        roots.add(moduleName);
        Method resolve = configC.getMethod("resolve", finderC, List.class, finderC, Collection.class);
        Object config = resolve.invoke(null, finder, parents, emptyFinder, roots);

        // 3. Define the layer with its own class loader, child of the game's loader.
        List<Object> parentLayers = new ArrayList<Object>();
        parentLayers.add(parent);
        Method define = layerC.getMethod("defineModulesWithOneLoader", configC, List.class, ClassLoader.class);
        Object controller = define.invoke(null, config, parentLayers, cl);
        Object layer = controllerC.getMethod("layer").invoke(controller);

        // 4. Find the module and load (not initialize) the mod's class.
        Optional<?> found = (Optional<?>) layerC.getMethod("findModule", String.class).invoke(layer, moduleName);
        if (!found.isPresent()) {
            HotswapAgent.log("Live layer: module '" + moduleName + "' was not found in the new layer.");
            return null;
        }
        HotswapAgent.log("Live layer: module '" + moduleName + "' built for " + jar.getFileName()
                + " (@Mod class " + className + ").");
        return new Object[] {layer, className};
    }

    /** Finds the first class in the jar whose bytes mention the @Mod annotation. Test-level check only. */
    private static String findModClass(Path jar) throws Exception {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!e.getName().endsWith(".class") || e.getName().endsWith("module-info.class")) {
                    continue;
                }
                byte[] bytes;
                try (InputStream in = zip.getInputStream(e)) {
                    bytes = readAll(in);
                }
                if (containsAscii(bytes, MOD_DESCRIPTOR)) {
                    return e.getName().substring(0, e.getName().length() - ".class".length()).replace('/', '.');
                }
            }
        }
        return null;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static boolean containsAscii(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + n.length <= haystack.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
