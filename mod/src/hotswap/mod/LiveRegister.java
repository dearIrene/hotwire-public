package hotswap.mod;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import hotswap.agent.HotswapAgent;

/**
 * Stage 2b of the live loader. Adds a live-loaded mod to Forge's mod list and creates its
 * mod container, the same objects Forge creates at startup. Everything goes through
 * reflection, because Forge's classes are only visible inside the game.
 *
 * Skips a mod whose ID is already loaded, so a copy in "mods" is never doubled up.
 */
final class LiveRegister {

    private LiveRegister() {
    }

    static void register(Path jar, Object modFile, Object fileInfo, List<?> mods) throws Throwable {
        if (mods.isEmpty()) {
            return;
        }
        Object info = mods.get(0);
        ClassLoader cl = LiveRegister.class.getClassLoader();
        Class<?> infoC = Class.forName("net.minecraftforge.forgespi.language.IModInfo", true, cl);
        Class<?> modListC = Class.forName("net.minecraftforge.fml.ModList", true, cl);
        Class<?> containerC = Class.forName("net.minecraftforge.fml.ModContainer", true, cl);
        Class<?> fmlContainerC = Class.forName("net.minecraftforge.fml.javafmlmod.FMLModContainer", true, cl);
        Class<?> scanC = Class.forName("net.minecraftforge.forgespi.language.ModFileScanData", true, cl);
        Class<?> modFileIface = Class.forName("net.minecraftforge.forgespi.locating.IModFile", true, cl);
        Class<?> layerC = Class.forName("java.lang.ModuleLayer", true, cl);

        String modId = (String) infoC.getMethod("getModId").invoke(info);
        Object modList = modListC.getMethod("get").invoke(null);

        if ((Boolean) modListC.getMethod("isLoaded", String.class).invoke(modList, modId)) {
            HotswapAgent.log("Live register: '" + modId + "' is already loaded by Forge, so the live copy is skipped. "
                    + "Move its jar out of the mods folder to test live loading.");
            return;
        }

        Class<?> fileInfoC = Class.forName("net.minecraftforge.forgespi.language.IModFileInfo", true, cl);
        String wanted = (String) fileInfoC.getMethod("moduleName").invoke(fileInfo);
        HotswapAgent.log("Live register: Forge names this module '" + wanted + "'.");
        Object[] built = LiveLayer.buildLayer(jar, wanted);
        if (built == null) {
            return;
        }
        Object layer = built[0];
        String className = (String) built[1];
        // Forge expects scan data for every mod; a live-loaded jar has none, so use an empty one.
        Object scanData = modFileIface.getMethod("getScanResult").invoke(modFile);
        if (scanData == null) {
            scanData = Class.forName("net.minecraftforge.forgespi.language.ModFileScanData", true, cl)
                    .getConstructor().newInstance();
        }

        // 1. The container: Forge's own constructor finds the class in our layer.
        Object container = fmlContainerC.getConstructor(infoC, String.class, scanC, layerC)
                .newInstance(info, className, scanData, layer);

        // 2. Add it to the mod list. setLoadedMods rebuilds the sorted and indexed views.
        List<Object> all = new ArrayList<Object>((List<?>) readField(modList, modListC, "mods"));
        all.add(container);
        Method setLoaded = modListC.getDeclaredMethod("setLoadedMods", List.class);
        setLoaded.setAccessible(true);
        setLoaded.invoke(modList, all);

        // 3. The file and mod info lists Forge uses for lookups.
        listAdd(readField(modList, modListC, "modFiles"), fileInfo);
        listAdd(readField(modList, modListC, "sortedList"), info);
        @SuppressWarnings("unchecked")
        Map<Object, Object> byId = (Map<Object, Object>) readField(modList, modListC, "fileById");
        byId.put(modId, fileInfo);

        boolean nowLoaded = (Boolean) modListC.getMethod("isLoaded", String.class).invoke(modList, modId);
        HotswapAgent.log("Live register: added '" + modId + "' to Forge's mod list. Forge now reports loaded = "
                + nowLoaded + ".");

        // 4. Stage 3: run the mod's startup steps, the same ones Forge runs at launch.
        runStartup(container, fmlContainerC, containerC, cl);

        // 5. Register the mod's event handlers ourselves, since Forge cannot for live mods.
        Object mod = containerC.getMethod("getMod").invoke(container);
        LiveTooltips.register(jar, mod.getClass().getClassLoader());
        int handlers = LiveHandlers.register(modId, jar, mod.getClass().getClassLoader());
        HotswapAgent.log("Live handlers: registered " + handlers + " event handler(s) for '" + modId + "'.");

        // 6. Forge builds the mod resource packs once, at startup. Add this mod's pack, then reload.
        addResourcePack(modFile, fileInfo, cl);
        reloadResources(cl);
    }

    /** Live mods' resource packs; every freshly built combined pack gets all of them added. */
    private static final java.util.List<Object> LIVE_PACKS = new java.util.concurrent.CopyOnWriteArrayList<Object>();
    private static volatile boolean supplierHooked;

    /** Adds one live pack to a combined mod pack: copies its read-only lists and maps into editable ones first. */
    @SuppressWarnings("unchecked")
    private static void patchCombined(Object combined, Object pack, ClassLoader cl) throws Exception {
        Class<?> delegatingC = Class.forName("net.minecraftforge.resource.DelegatingPackResources", true, cl);
        Class<?> packTypeC = Class.forName("net.minecraft.server.packs.PackType", true, cl);
        java.lang.reflect.Field delegates = delegatingC.getDeclaredField("delegates");
        delegates.setAccessible(true);
        java.util.List<Object> newList = new java.util.ArrayList<Object>((java.util.List<Object>) delegates.get(combined));
        if (!newList.contains(pack)) {
            newList.add(pack);
        }
        delegates.set(combined, newList);
        for (Object type : packTypeC.getEnumConstants()) {
            String fieldName = type.toString().equals("CLIENT_RESOURCES") ? "namespacesAssets"
                    : type.toString().equals("SERVER_DATA") ? "namespacesData" : null;
            if (fieldName == null) {
                continue;
            }
            java.util.Set<String> namespaces = (java.util.Set<String>) pack.getClass()
                    .getMethod("m_5698_", packTypeC).invoke(pack, type);
            java.lang.reflect.Field index = delegatingC.getDeclaredField(fieldName);
            index.setAccessible(true);
            java.util.Map<String, java.util.List<Object>> oldMap = (java.util.Map<String, java.util.List<Object>>) index.get(combined);
            java.util.Map<String, java.util.List<Object>> newMap = new java.util.HashMap<String, java.util.List<Object>>();
            for (java.util.Map.Entry<String, java.util.List<Object>> e : oldMap.entrySet()) {
                newMap.put(e.getKey(), new java.util.ArrayList<Object>(e.getValue()));
            }
            for (String ns : namespaces) {
                java.util.List<Object> list = newMap.computeIfAbsent(ns, k -> new java.util.ArrayList<Object>());
                if (!list.contains(pack)) {
                    list.add(pack);
                }
            }
            index.set(combined, newMap);
        }
    }

    /** Wraps the "build the pack" step of one mod_resources Pack, so each new combined pack gets the live packs added. */
    private static boolean hookPack(Object modPack, ClassLoader cl) throws Exception {
        Class<?> packC = Class.forName("net.minecraft.server.packs.repository.Pack", true, cl);
        if (!packC.isInstance(modPack)) {
            return false;
        }
        final Class<?> delegatingC = Class.forName("net.minecraftforge.resource.DelegatingPackResources", true, cl);
        String id = null;
        java.lang.reflect.Field supF = null;
        for (java.lang.reflect.Field f : packC.getDeclaredFields()) {
            if (f.getType() == String.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                id = (String) f.get(modPack);
            }
            if (f.getType().getName().endsWith("ResourcesSupplier")) {
                supF = f;
            }
        }
        if (!"mod_resources".equals(id) || supF == null) {
            return false;
        }
        supF.setAccessible(true);
        final Object original = supF.get(modPack);
        if (java.lang.reflect.Proxy.isProxyClass(original.getClass())) {
            return true;
        }
        final Class<?> supC = supF.getType();
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(supC.getClassLoader(), new Class<?>[] { supC },
                (p, m, args) -> {
                    Object res;
                    try {
                        res = m.invoke(original, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if (res != null && delegatingC.isInstance(res)) {
                        try {
                            for (Object lp : LIVE_PACKS) {
                                patchCombined(res, lp, cl);
                            }
                            HotswapAgent.log("Live resources: a fresh combined pack was built; added " + LIVE_PACKS.size() + " live pack(s) to it.");
                        } catch (Throwable t) {
                            HotswapAgent.log("Live resources: could not patch a fresh combined pack (" + describe(t) + ")");
                        }
                    }
                    return res;
                });
        supF.set(modPack, proxy);
        return true;
    }

    /** Hooks the current mod_resources pack, and the pack sources so packs rebuilt on a reload are hooked too. */
    private static void installSupplierHook(Object repo, ClassLoader cl) {
        try {
            Class<?> packC = Class.forName("net.minecraft.server.packs.repository.Pack", true, cl);
            int hooked = 0;
            for (Object x : (Iterable<?>) repo.getClass().getMethod("m_10519_").invoke(repo)) {
                if (packC.isInstance(x) && hookPack(x, cl)) {
                    hooked++;
                }
            }
            HotswapAgent.log("Live resources: hooked " + hooked + " mod_resources pack(s) that exist right now.");
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: could not hook the mod_resources pack (" + describe(t) + ")");
        }
        hookSources(repo, cl);
    }

    /** A reload rebuilds the packs from the repository's sources, so wrap each source to hook the packs it builds. */
    @SuppressWarnings("unchecked")
    private static void hookSources(Object repo, ClassLoader cl) {
        if (supplierHooked) {
            return;
        }
        try {
            Class<?> rsC = Class.forName("net.minecraft.server.packs.repository.RepositorySource", true, cl);
            java.lang.reflect.Field setF = null;
            java.util.List<Object> originals = new java.util.ArrayList<Object>();
            for (java.lang.reflect.Field f : repo.getClass().getDeclaredFields()) {
                if (java.util.Set.class.isAssignableFrom(f.getType()) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    Object v = f.get(repo);
                    if (v instanceof java.util.Set) {
                        boolean all = !((java.util.Set<?>) v).isEmpty();
                        for (Object e : (java.util.Set<?>) v) {
                            if (!rsC.isInstance(e)) {
                                all = false;
                            }
                        }
                        if (all) {
                            setF = f;
                            originals.addAll((java.util.Set<Object>) v);
                        }
                    }
                }
            }
            if (setF == null) {
                HotswapAgent.log("Live resources: could not find the pack sources to hook.");
                return;
            }
            java.util.List<Object> wrapped = new java.util.ArrayList<Object>();
            for (final Object src : originals) {
                wrapped.add(java.lang.reflect.Proxy.newProxyInstance(rsC.getClassLoader(), new Class<?>[] { rsC },
                        (p, m, args) -> {
                            try {
                                if (m.getParameterCount() == 1 && args[0] instanceof java.util.function.Consumer) {
                                    final java.util.function.Consumer<Object> real = (java.util.function.Consumer<Object>) args[0];
                                    java.util.function.Consumer<Object> hookedConsumer = pk -> {
                                        try {
                                            hookPack(pk, cl);
                                        } catch (Throwable t) {
                                            HotswapAgent.log("Live resources: could not hook a rebuilt pack (" + describe(t) + ")");
                                        }
                                        real.accept(pk);
                                    };
                                    return m.invoke(src, hookedConsumer);
                                }
                                return m.invoke(src, args);
                            } catch (java.lang.reflect.InvocationTargetException e) {
                                throw e.getCause();
                            }
                        }));
            }
            Object newSet = new java.util.LinkedHashSet<Object>(wrapped);
            if (setF.getType().getName().endsWith("ImmutableSet")) {
                newSet = setF.getType().getMethod("copyOf", java.util.Collection.class).invoke(null, wrapped);
            }
            setF.set(repo, newSet);
            supplierHooked = true;
            HotswapAgent.log("Live resources: wrapped " + wrapped.size() + " pack source(s) so packs rebuilt on a reload are hooked too.");
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: could not wrap the pack sources (" + describe(t) + ")");
        }
    }

    /**
     * Forge's combined "mod_resources" pack is built once, from a fixed list of mods, and reused on every reload.
     * Add the live pack to that list and to its namespace index, so the game finds the mod's files.
     */
    @SuppressWarnings("unchecked")
    private static void addToCombinedPack(Object pack, ClassLoader cl) {
        try {
            Class<?> mcC = Class.forName("net.minecraft.client.Minecraft", true, cl);
            Object mc = mcC.getMethod("m_91087_").invoke(null);
            Object repo = mcC.getMethod("m_91099_").invoke(mc);
            if (!LIVE_PACKS.contains(pack)) {
                LIVE_PACKS.add(pack);
            }
            installSupplierHook(repo, cl);
            Class<?> delegatingC = Class.forName("net.minecraftforge.resource.DelegatingPackResources", true, cl);
            Class<?> packTypeC = Class.forName("net.minecraft.server.packs.PackType", true, cl);
            Object combined = null;
            for (Object p : (Iterable<?>) repo.getClass().getMethod("m_10525_").invoke(repo)) {
                if (delegatingC.isInstance(p)) {
                    combined = p;
                }
            }
            if (combined == null) {
                HotswapAgent.log("Live resources: could not find Forge's combined mod pack.");
                return;
            }
            try {
                java.lang.reflect.Field delegates = delegatingC.getDeclaredField("delegates");
                delegates.setAccessible(true);
                // Forge's list is read-only, so replace it with a mutable copy first.
                java.util.List<Object> oldList = (java.util.List<Object>) delegates.get(combined);
                java.util.List<Object> newList = new java.util.ArrayList<Object>(oldList);
                newList.add(pack);
                delegates.set(combined, newList);
            } catch (Throwable t) {
                HotswapAgent.log("Live resources: could not add to the combined pack's list (" + describe(t) + ")");
            }
            for (Object type : packTypeC.getEnumConstants()) {
                String fieldName = type.toString().equals("CLIENT_RESOURCES") ? "namespacesAssets"
                        : type.toString().equals("SERVER_DATA") ? "namespacesData" : null;
                if (fieldName == null) {
                    continue;
                }
                java.util.Set<String> namespaces = (java.util.Set<String>) pack.getClass()
                        .getMethod("m_5698_", packTypeC).invoke(pack, type);
                java.lang.reflect.Field index = delegatingC.getDeclaredField(fieldName);
                index.setAccessible(true);
                java.util.Map<String, java.util.List<Object>> oldMap = (java.util.Map<String, java.util.List<Object>>) index.get(combined);
                // Forge's maps and their lists are read-only, so copy them into mutable ones first.
                java.util.Map<String, java.util.List<Object>> newMap = new java.util.HashMap<String, java.util.List<Object>>();
                for (java.util.Map.Entry<String, java.util.List<Object>> e : oldMap.entrySet()) {
                    newMap.put(e.getKey(), new java.util.ArrayList<Object>(e.getValue()));
                }
                for (String ns : namespaces) {
                    newMap.computeIfAbsent(ns, k -> new java.util.ArrayList<Object>()).add(pack);
                }
                index.set(combined, newMap);
                HotswapAgent.log("Live resources: combined index '" + fieldName + "' has 'appleskin': "
                        + newMap.containsKey("appleskin") + ", the pack's namespaces: " + namespaces);
            }
            try {
                Class<?> rlC = Class.forName("net.minecraft.resources.ResourceLocation", true, cl);
                Object rl = rlC.getConstructor(String.class, String.class).newInstance("appleskin", "textures/icons.png");
                Class<?> packResC = Class.forName("net.minecraft.server.packs.PackResources", true, cl);
                Object clientType = null;
                for (Object t : packTypeC.getEnumConstants()) {
                    if (t.toString().equals("CLIENT_RESOURCES")) {
                        clientType = t;
                    }
                }
                Object found = null;
                Class<?> supType = null;
                for (java.lang.reflect.Method m : packResC.getMethods()) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 2 && pt[0] == packTypeC && pt[1] == rlC && m.getReturnType().getName().endsWith("IoSupplier")) {
                        found = m.invoke(pack, clientType, rl);
                        supType = m.getReturnType();
                    }
                }
                String openResult = "not tried";
                if (found != null) {
                    try {
                        // The read method's name is scrambled at runtime, so find the one zero-argument method.
                        java.lang.reflect.Method read = null;
                        for (java.lang.reflect.Method m2 : supType.getMethods()) {
                            if (m2.getParameterCount() == 0 && m2.getReturnType() != void.class) {
                                read = m2;
                            }
                        }
                        Object stream = read.invoke(found);
                        openResult = "opened ok";
                        if (stream instanceof java.io.Closeable) {
                            ((java.io.Closeable) stream).close();
                        }
                    } catch (Throwable t) {
                        openResult = "opening failed (" + describe(t) + ")";
                    }
                }
                HotswapAgent.log("Live resources: probe of appleskin:textures/icons.png from the live pack: "
                        + (found == null ? "NOT FOUND" : "found, " + openResult));
            } catch (Throwable t) {
                HotswapAgent.log("Live resources: probe failed (" + describe(t) + ")");
            }
            HotswapAgent.log("Live resources: added the mod's files to the combined mod pack.");
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: could not update the combined mod pack (" + describe(t) + ")");
        }
    }

    /** Diagnostic: logs what the game's pack repository reports after a reload. */
    private static void logPackRepository(Object mc) {
        try {
            ClassLoader mcl = mc.getClass().getClassLoader();
            Class<?> rlC = Class.forName("net.minecraft.resources.ResourceLocation", true, mcl);
            Object rl = rlC.getConstructor(String.class, String.class).newInstance("appleskin", "textures/icons.png");
            Object rm = mc.getClass().getMethod("m_91098_").invoke(mc);
            Class<?> rmC = Class.forName("net.minecraft.server.packs.resources.ResourceManager", true, mcl);
            String result = "no lookup method found";
            for (java.lang.reflect.Method m : rmC.getMethods()) {
                if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == rlC && m.getReturnType() == java.util.Optional.class) {
                    Object opt = m.invoke(rm, rl);
                    result = ((java.util.Optional<?>) opt).isPresent() ? "found" : "NOT FOUND";
                }
            }
            HotswapAgent.log("Live resources: the game's resource manager lookup of appleskin:textures/icons.png: " + result);
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: game lookup probe failed (" + describe(t) + ")");
        }
        try {
            Object repo = mc.getClass().getMethod("m_91099_").invoke(mc);
            HotswapAgent.log("Live packs: repository is " + repo.getClass().getName() + ".");
            for (Method m : repo.getClass().getMethods()) {
                if (m.getParameterCount() != 0) {
                    continue;
                }
                Class<?> r = m.getReturnType();
                if (!java.util.Collection.class.isAssignableFrom(r)) {
                    continue;
                }
                Object value = m.invoke(repo);
                String text = String.valueOf(value);
                if (text.length() > 900) {
                    text = text.substring(0, 900) + "...";
                }
                HotswapAgent.log("Live packs: " + m.getName() + " -> " + text);
            }
        } catch (Throwable t) {
            HotswapAgent.log("Live packs: could not read the pack repository (" + describe(t) + ")");
        }
    }

    /** Adds the live mod's files to Forge's resource-pack map, which only exists for startup mods. */
    private static void addResourcePack(Object modFile, Object fileInfo, ClassLoader cl) {
        try {
            Class<?> rplC = Class.forName("net.minecraftforge.resource.ResourcePackLoader", true, cl);
            Class<?> infoC = Class.forName("net.minecraftforge.forgespi.language.IModFileInfo", true, cl);
            Object pack = rplC.getMethod("createPackForMod", infoC).invoke(null, fileInfo);
            java.lang.reflect.Field field = rplC.getDeclaredField("modResourcePacks");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<Object, Object> packs = (java.util.Map<Object, Object>) field.get(null);
            if (packs == null) {
                HotswapAgent.log("Live resources: Forge's resource-pack map is missing, so the mod's files cannot be added.");
                return;
            }
            packs.put(modFile, pack);
            HotswapAgent.log("Live resources: added the mod's resource pack to Forge's list.");
            addToCombinedPack(pack, cl);
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: could not add the mod's resource pack (" + describe(t) + ")");
        }
    }

    /**
     * Removes the game's loading screen while the reload runs, so the player isn't blocked by it.
     * The reload itself keeps going; only the full-screen overlay is cleared, on the game thread.
     */
    private static void hideLoadingScreen(Class<?> mcC, Object mc, java.util.concurrent.CompletableFuture<?> future) {
        Thread t = new Thread(() -> {
            try {
                java.lang.reflect.Field overlayF = null;
                for (java.lang.reflect.Field f : mcC.getDeclaredFields()) {
                    if (f.getType().getName().equals("net.minecraft.client.gui.screens.Overlay")) {
                        f.setAccessible(true);
                        overlayF = f;
                    }
                }
                if (overlayF == null) {
                    HotswapAgent.log("Live resources: could not find the loading screen field, so it stays.");
                    return;
                }
                final java.lang.reflect.Field of = overlayF;
                final Class<?> loadingC = Class.forName("net.minecraft.client.gui.screens.LoadingOverlay", true, mcC.getClassLoader());
                final Method execute = mcC.getMethod("execute", Runnable.class);
                while (!future.isDone()) {
                    Thread.sleep(50);
                    execute.invoke(mc, (Runnable) () -> {
                        try {
                            Object cur = of.get(mc);
                            if (cur != null && loadingC.isInstance(cur)) {
                                of.set(mc, null);
                            }
                        } catch (Throwable ignored) {
                        }
                    });
                }
            } catch (Throwable t2) {
                HotswapAgent.log("Live resources: could not hide the loading screen (" + describe(t2) + ")");
            }
        }, "Hotswap-HideLoading");
        t.setDaemon(true);
        t.start();
    }

    /** Runs a resource reload on the game thread (Minecraft.reloadResourcePacks, SRG m_91391_). */
    private static void reloadResources(ClassLoader cl) {
        try {
            Class<?> mcC = Class.forName("net.minecraft.client.Minecraft", true, cl);
            final Object mc = mcC.getMethod("m_91087_").invoke(null);
            final Method reload = mcC.getMethod("m_91391_");
            Runnable task = () -> {
                HotswapAgent.log("Live resources: reload task is running on the game thread.");
                try {
                    Object future = reload.invoke(mc);
                    HotswapAgent.log("Live resources: reload requested (" + future + ").");
                    if (future instanceof java.util.concurrent.CompletableFuture) {
                        hideLoadingScreen(mcC, mc, (java.util.concurrent.CompletableFuture<?>) future);
                        ((java.util.concurrent.CompletableFuture<?>) future).whenComplete((v, err) -> {
                                HotswapAgent.log("Live resources: reload finished" + (err == null ? "." : " with error: " + describe(err)));
                                logPackRepository(mc);
                            });
                    }
                } catch (Throwable t) {
                    HotswapAgent.log("Live resources: reload failed (" + describe(t) + ")");
                }
            };
            mcC.getMethod("execute", Runnable.class).invoke(mc, task);
            HotswapAgent.log("Live resources: asked the game to reload resources so the mod's textures load.");
        } catch (Throwable t) {
            HotswapAgent.log("Live resources: could not request a reload (" + describe(t) + ")");
        }
    }

    /** Creates the mod instance (constructor), then fires FMLCommonSetupEvent on its mod bus. */
    private static void runStartup(Object container, Class<?> fmlContainerC, Class<?> containerC, ClassLoader cl) {
        // Forge keeps "which mod is running" per thread. Set it for this thread, as Forge does at startup.
        Object loadingCtx;
        java.lang.reflect.Method setActive;
        try {
            Class<?> ctxC = Class.forName("net.minecraftforge.fml.ModLoadingContext", true, cl);
            loadingCtx = ctxC.getMethod("get").invoke(null);
            setActive = ctxC.getMethod("setActiveContainer", containerC);
        } catch (Throwable t) {
            HotswapAgent.log("Live startup: could not set the loading context: " + describe(t));
            return;
        }
        try {
            setActive.invoke(loadingCtx, container);
            java.lang.reflect.Method construct = fmlContainerC.getDeclaredMethod("constructMod");
            construct.setAccessible(true);
            construct.invoke(container);
            HotswapAgent.log("Live startup: mod constructor ran.");
            // The constructor registers the mod's configs, so load them now, before any event reads them.
            Object constructed = containerC_getMod(container);
            LiveConfig.load(container, constructed.getClass().getClassLoader());
        } catch (Throwable t) {
            HotswapAgent.log("Live startup: constructor step failed: " + describe(t));
            clearActive(setActive, loadingCtx);
            return;
        }
        try {
            Class<?> stageC = Class.forName("net.minecraftforge.fml.ModLoadingStage", true, cl);
            Object stage = stageC.getField("COMMON_SETUP").get(null);
            Class<?> eventC = Class.forName("net.minecraftforge.eventbus.api.Event", true, cl);
            Class<?> setupC = Class.forName("net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent", true, cl);
            Object event = setupC.getConstructor(containerC, stageC).newInstance(container, stage);
            java.lang.reflect.Method accept = containerC.getDeclaredMethod("acceptEvent", eventC);
            accept.setAccessible(true);
            accept.invoke(container, event);
            HotswapAgent.log("Live startup: common setup event fired.");
        } catch (Throwable t) {
            HotswapAgent.log("Live startup: common setup step failed: " + describe(t));
        } finally {
            clearActive(setActive, loadingCtx);
        }

        // Client setup runs separately, so a failed common setup does not stop it (HUD code often lives here).
        try {
            setActive.invoke(loadingCtx, container);
            Class<?> stageC = Class.forName("net.minecraftforge.fml.ModLoadingStage", true, cl);
            Object stage = stageC.getField("SIDED_SETUP").get(null);
            Class<?> eventC = Class.forName("net.minecraftforge.eventbus.api.Event", true, cl);
            Class<?> clientC = Class.forName("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent", true, cl);
            Object event = clientC.getConstructor(containerC, stageC).newInstance(container, stage);
            java.lang.reflect.Method accept = containerC.getDeclaredMethod("acceptEvent", eventC);
            accept.setAccessible(true);
            // Forge's event system looks up generated helper classes through the thread's class loader.
            // Give it the mod's own loader while the client setup runs.
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            Object mod = containerC.getMethod("getMod").invoke(container);
            thread.setContextClassLoader(mod.getClass().getClassLoader());
            try {
                accept.invoke(container, event);
            } finally {
                thread.setContextClassLoader(previous);
            }
            HotswapAgent.log("Live startup: client setup event fired.");
        } catch (Throwable t) {
            HotswapAgent.log("Live startup: client setup step failed: " + describe(t));
        } finally {
            clearActive(setActive, loadingCtx);
        }
    }

    private static Object containerC_getMod(Object container) throws Exception {
        return container.getClass().getMethod("getMod").invoke(container);
    }

    private static void clearActive(java.lang.reflect.Method setActive, Object loadingCtx) {
        try {
            setActive.invoke(loadingCtx, new Object[] {null});
        } catch (Throwable ignored) {
            // Nothing else to do: the loading context is only used during startup.
        }
    }

    private static String describe(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return t + (root != t ? " (cause: " + root + ")" : "");
    }

    /** Removes a live-loaded mod from Forge's lists so it can be loaded again. */
    /** Forgets a mod's configs, so a later load of the same mod doesn't report a config conflict. */
    @SuppressWarnings("unchecked")
    private static void removeConfigs(String modId, ClassLoader cl) {
        try {
            Class<?> trackerC = Class.forName("net.minecraftforge.fml.config.ConfigTracker", true, cl);
            Object tracker = trackerC.getField("INSTANCE").get(null);
            java.util.Map<String, Object> fm = (java.util.Map<String, Object>) trackerC.getMethod("fileMap").invoke(tracker);
            int removed = 0;
            for (java.util.Iterator<java.util.Map.Entry<String, Object>> it = fm.entrySet().iterator(); it.hasNext(); ) {
                Object cfg = it.next().getValue();
                if (modId.equals(cfg.getClass().getMethod("getModId").invoke(cfg))) {
                    it.remove();
                    removed++;
                }
            }
            HotswapAgent.log("Live unload: removed " + removed + " config(s) for '" + modId + "'.");
        } catch (Throwable t) {
            HotswapAgent.log("Live unload: could not remove the configs (" + describe(t) + ")");
        }
    }

    /** Takes a mod's live resource packs out of the list and out of the combined pack. */
    @SuppressWarnings("unchecked")
    private static void removeLivePacks(String modId, ClassLoader cl) {
        try {
            Class<?> mcC = Class.forName("net.minecraft.client.Minecraft", true, cl);
            Object mc = mcC.getMethod("m_91087_").invoke(null);
            Object repo = mcC.getMethod("m_91099_").invoke(mc);
            Class<?> packResC = Class.forName("net.minecraft.server.packs.PackResources", true, cl);
            Class<?> packTypeC = Class.forName("net.minecraft.server.packs.PackType", true, cl);
            Class<?> delegatingC = Class.forName("net.minecraftforge.resource.DelegatingPackResources", true, cl);
            Object clientType = null;
            for (Object t : packTypeC.getEnumConstants()) {
                if (t.toString().equals("CLIENT_RESOURCES")) {
                    clientType = t;
                }
            }
            java.util.List<Object> gone = new java.util.ArrayList<Object>();
            for (Object lp : LIVE_PACKS) {
                java.util.Set<String> ns = (java.util.Set<String>) packResC.getMethod("m_5698_", packTypeC).invoke(lp, clientType);
                if (ns.contains(modId)) {
                    gone.add(lp);
                }
            }
            if (gone.isEmpty()) {
                return;
            }
            LIVE_PACKS.removeAll(gone);
            Object combined = null;
            for (Object p : (Iterable<?>) repo.getClass().getMethod("m_10525_").invoke(repo)) {
                if (delegatingC.isInstance(p)) {
                    combined = p;
                }
            }
            if (combined == null) {
                return;
            }
            java.lang.reflect.Field delegates = delegatingC.getDeclaredField("delegates");
            delegates.setAccessible(true);
            java.util.List<Object> newList = new java.util.ArrayList<Object>((java.util.List<Object>) delegates.get(combined));
            newList.removeAll(gone);
            delegates.set(combined, newList);
            for (String fieldName : new String[] { "namespacesAssets", "namespacesData" }) {
                java.lang.reflect.Field index = delegatingC.getDeclaredField(fieldName);
                index.setAccessible(true);
                java.util.Map<String, java.util.List<Object>> oldMap = (java.util.Map<String, java.util.List<Object>>) index.get(combined);
                java.util.Map<String, java.util.List<Object>> newMap = new java.util.HashMap<String, java.util.List<Object>>();
                for (java.util.Map.Entry<String, java.util.List<Object>> e : oldMap.entrySet()) {
                    java.util.List<Object> copy = new java.util.ArrayList<Object>(e.getValue());
                    copy.removeAll(gone);
                    if (!copy.isEmpty()) {
                        newMap.put(e.getKey(), copy);
                    }
                }
                index.set(combined, newMap);
            }
            HotswapAgent.log("Live unload: removed " + gone.size() + " resource pack(s) for '" + modId + "'.");
        } catch (Throwable t) {
            HotswapAgent.log("Live unload: could not remove the resource packs (" + describe(t) + ")");
        }
    }

    static void unload(String modId) throws Throwable {
        LiveHandlers.deactivate(modId);
        ClassLoader cl = LiveRegister.class.getClassLoader();
        removeConfigs(modId, cl);
        removeLivePacks(modId, cl);
        Class<?> modListC = Class.forName("net.minecraftforge.fml.ModList", true, cl);
        Class<?> containerC = Class.forName("net.minecraftforge.fml.ModContainer", true, cl);
        Class<?> infoC = Class.forName("net.minecraftforge.forgespi.language.IModInfo", true, cl);
        Class<?> fileInfoC = Class.forName("net.minecraftforge.forgespi.language.IModFileInfo", true, cl);
        Object modList = modListC.getMethod("get").invoke(null);

        if (!(Boolean) modListC.getMethod("isLoaded", String.class).invoke(modList, modId)) {
            HotswapAgent.log("Live unload: '" + modId + "' is not loaded.");
            return;
        }
        List<?> containers = (List<?>) readField(modList, modListC, "mods");
        Object info = null;
        List<Object> kept = new ArrayList<Object>();
        for (Object c : containers) {
            if (modId.equals(containerC.getMethod("getModId").invoke(c))) {
                info = containerC.getMethod("getModInfo").invoke(c);
            } else {
                kept.add(c);
            }
        }
        if (info == null) {
            HotswapAgent.log("Live unload: '" + modId + "' has no container, so nothing was removed.");
            return;
        }

        // Forge's container list (also rebuilds the sorted and indexed views).
        Method setLoaded = modListC.getDeclaredMethod("setLoadedMods", List.class);
        setLoaded.setAccessible(true);
        setLoaded.invoke(modList, kept);

        // The file list, the mod info list and the lookup by ID.
        List<?> files = (List<?>) readField(modList, modListC, "modFiles");
        for (Iterator<?> it = files.iterator(); it.hasNext(); ) {
            Object f = it.next();
            List<?> mods = (List<?>) fileInfoC.getMethod("getMods").invoke(f);
            if (mods.contains(info)) {
                it.remove();
            }
        }
        listRemove(readField(modList, modListC, "sortedList"), info);
        @SuppressWarnings("unchecked")
        Map<Object, Object> byId = (Map<Object, Object>) readField(modList, modListC, "fileById");
        byId.remove(modId);

        boolean stillLoaded = (Boolean) modListC.getMethod("isLoaded", String.class).invoke(modList, modId);
        HotswapAgent.log("Live unload: removed '" + modId + "' from Forge's mod list. Forge now reports loaded = "
                + stillLoaded + ". Its classes stay in memory until the game closes.");
    }

    @SuppressWarnings("unchecked")
    private static void listRemove(Object list, Object item) {
        ((List<Object>) list).remove(item);
    }

    private static Object readField(Object target, Class<?> owner, String name) throws Exception {
        java.lang.reflect.Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @SuppressWarnings("unchecked")
    private static void listAdd(Object list, Object item) {
        ((List<Object>) list).add(item);
    }
}
