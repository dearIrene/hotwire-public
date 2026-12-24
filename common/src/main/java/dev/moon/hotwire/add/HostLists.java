package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.engine.LifecycleListeners;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.SodiumSettingsPages;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.update.LiveNames;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class HostLists {
    private static final Logger LOGGER = LoggerFactory.getLogger(HostLists.class);
    private static final String MENU = "com.terraformersmc.modmenu.ModMenu";
    private static final String MENU_MOD = "com.terraformersmc.modmenu.util.mod.fabric.FabricMod";
    private static final String MENU_API = "com.terraformersmc.modmenu.api.ModMenuApi";
    private static final String MENU_NO_SCREEN = "com.terraformersmc.modmenu.util.NullScreenFactory";
    private static final String MENU_ENTRY = "com.terraformersmc.modmenu.util.mod.Mod";
    private static final String MENU_SCREEN = "com.terraformersmc.modmenu.gui.ModsScreen";
    private static final String MULTIMAP = "com.google.common.collect.Multimap";
    private static final String SODIUM = "net.caffeinemc.mods.sodium.client.config.ConfigManager";
    private static final String SODIUM_KEY = "sodium:config_api_user";
    private static final String VOICE_PLUGINS = "de.maxhenkel.voicechat.plugins.PluginManager";
    private static final String VOICE_PLUGIN = "de.maxhenkel.voicechat.api.VoicechatPlugin";
    private static final String VOICE_API = "de.maxhenkel.voicechat.api.VoicechatApi";
    private static final String VOICE_SERVER_API = "de.maxhenkel.voicechat.plugins.impl.VoicechatServerApiImpl";
    private static final String LIBJF_REGISTERED = "jfronny.libjf.config.impl.entrypoint.JfConfigSafe";
    private static final String LIBJF_DSL = "jfronny.libjf.config.api.v2.dsl.DSL";
    private static final String LIBJF_CONFIG = "jfronny.libjf.config.api.v2.JfCustomConfig";
    private static final String LIBJF_NAMINGS = "jfronny.libjf.config.impl.io.Namings";
    private static final String ICEBERG_CONFIGS = "com.anthonyhilyard.iceberg.fabric.config.ConfigTracker";
    private static final String PORT_START = "fuzs.forgeconfigapiport.fabric.impl.handler.ServerLifecycleHandler";
    private static final String LIBJF_NAMING = "jfronny.libjf.config.api.v2.Naming$Custom";
    private static final String WALKSY = "main.walksy.lib.core.WalksyLib";
    private static final String WALKSY_API = "main.walksy.lib.api.WalksyLibApi";
    private static final String WALKSY_CONFIG = "main.walksy.lib.api.config.Config";
    private static final String WALKSY_MOD = "main.walksy.lib.core.mods.Mod";

    private HostLists() {
    }

    private static final Set<String> SCREENS_DUE = ConcurrentHashMap.newKeySet();

    private static final Set<String> PAGES_DUE = ConcurrentHashMap.newKeySet();

    public static void listMissing(Collection<String> cameOn, Executor game) {
        if (!FabricLoader.getInstance().isModLoaded("modmenu")
                || LifecycleListeners.findStarting().contains("modmenu")) {
            return;
        }
        boolean menuBack = cameOn.contains("modmenu");
        game.execute(() -> {
            ClassLoader loader = HostLists.class.getClassLoader();
            Class<?> menu = find(loader, MENU);
            if (menu == null) {
                return;
            }
            try {
                Map<String, Object> listed = readMap(menu, "MODS");
                List<ModContainer> missing = (menuBack ? FabricLoader.getInstance().getAllMods().stream()
                        : cameOn.stream().flatMap(id -> FabricLoader.getInstance().getModContainer(id).stream()))
                        .filter(mod -> !listed.containsKey(mod.getMetadata().getId()))
                        .sorted(Comparator.comparingInt(HostLists::countContainers)).toList();
                missing.forEach(mod -> listInMenu(loader, mod.getMetadata().getId(), mod));

                Collection<?> children = getChildren(menu, loader);
                Map<String, Object> roots = readMap(menu, "ROOT_MODS");
                for (String id : cameOn) {
                    Object mod = listed.get(id);
                    if (mod != null && !roots.containsKey(id) && !children.contains(mod)) {
                        roots.put(id, mod);
                        moveUnderParent(menu, loader, id);
                    }
                }

                for (ModContainer mod : missing) {
                    moveUnderParent(menu, loader, mod.getMetadata().getId());
                }
                List<String> due = SCREENS_DUE.stream().filter(id -> !LoaderModList.isHidden(id)).toList();
                if (!due.isEmpty()) {
                    refreshScreens(due);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] the mods added while Mod Menu was off could not be listed in it; they show"
                        + " there after a restart", e);
            }
        });
    }

    public static void dropHidden(Supplier<@Nullable Object> openScreen, Executor game) {
        if (!FabricLoader.getInstance().isModLoaded("modmenu")) {
            return;
        }

        Set<String> hidden = LoaderModList.getHidden();
        game.execute(() -> {
            ClassLoader loader = HostLists.class.getClassLoader();
            Class<?> menu = find(loader, MENU);
            if (menu == null) {
                return;
            }
            try {
                Map<String, Object> listed = readMap(menu, "MODS");
                Map<String, Object> roots = readMap(menu, "ROOT_MODS");
                Collection<?> children = getChildren(menu, loader);
                Method getId = LiveNames.findRunning(MENU_ENTRY, loader).getMethod("getId");
                List<Object> all = new ArrayList<>(listed.values());
                all.addAll(roots.values());
                all.addAll(children);
                List<Object> left = new ArrayList<>();
                for (Object mod : all) {
                    String id = String.valueOf(getId.invoke(mod));
                    if (hidden.contains(id) && !FabricLoader.getInstance().isModLoaded(id)) {
                        left.add(mod);
                    }
                }
                if (!left.isEmpty()) {
                    listed.values().removeAll(left);
                    roots.values().removeAll(left);
                    children.removeAll(left);
                    menu.getMethod("clearModCountCache").invoke(null);
                }
                Object screen = openScreen.get();
                if (screen != null && screen.getClass().getName().equals(MENU_SCREEN)) {
                    Field list = screen.getClass().getDeclaredField("modList");
                    list.setAccessible(true);
                    Object widget = list.get(screen);
                    if (widget != null) {
                        widget.getClass().getMethod("reloadFilters").invoke(widget);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] the mods that are off could not be taken out of Mod Menu's list", e);
            }
        });
    }

    private static int countContainers(ModContainer mod) {
        int depth = 0;
        for (ModContainer at = mod; at.getContainingMod().isPresent() && depth < 16; depth++) {
            at = at.getContainingMod().get();
        }
        return depth;
    }

    public static void refreshScreens(List<String> ids) {
        ClassLoader game = HostLists.class.getClassLoader();
        Class<?> menu = find(game, MENU);
        if (menu == null) {
            return;
        }
        if (LoaderModList.isHidden("modmenu")) {
            SCREENS_DUE.addAll(ids);
            return;
        }
        for (String id : ids) {
            try {
                if (LoaderModList.isHidden(id) || !readMap(menu, "MODS").containsKey(id)) {
                    SCREENS_DUE.add(id);
                    continue;
                }
                SCREENS_DUE.remove(id);
                Class<?> api = LiveNames.findRunning(MENU_API, game);

                if (!addScreens(menu, api, findNoScreen(game), id, makeEntrypoints("modmenu", id, api))) {
                    readMap(menu, "configScreenFactories").remove(id);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] {}'s Mod Menu screen could not be read again; it is there after a restart", id,
                        e);
            }
        }
    }

    public static void join(List<String> ids) {
        ClassLoader game = HostLists.class.getClassLoader();
        for (String id : ids.reversed()) {
            FabricLoader.getInstance().getModContainer(id).ifPresent(container -> listInMenu(game, id, container));
        }
        ids.forEach(id -> addSodiumPages(game, id));
        ids.forEach(id -> addLibJfConfigs(game, id));
        ids.forEach(id -> addVoicePlugins(game, id));
        ids.forEach(id -> addWalksyConfigs(game, id));
        loadIcebergConfigs(game);
    }

    private static void loadIcebergConfigs(ClassLoader game) {
        if (!FabricLoader.getInstance().isModLoaded("iceberg")) {
            return;
        }
        try {
            Class<?> tracker = LiveNames.findRunning(ICEBERG_CONFIGS, game);
            Object instance = tracker.getField("INSTANCE").get(null);
            Field files = tracker.getDeclaredField("fileMap");
            files.setAccessible(true);
            for (Object info : new ArrayList<Object>(((Map<?, ?>) files.get(instance)).values())) {
                Method spec = info.getClass().getDeclaredMethod("getSpec");
                spec.setAccessible(true);
                Object config = spec.invoke(info);

                Field values = config.getClass().getDeclaredField("childConfig");
                values.setAccessible(true);
                if (values.get(config) == null) {
                    tracker.getMethod("openConfig", info.getClass(), Path.class).invoke(instance, info,
                            FabricLoader.getInstance().getConfigDir());
                    LOGGER.info("[Hotwire] a config registered with Iceberg since the start is loaded");
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] Iceberg's configs registered since the start could not be loaded", e);
        }
    }

    public static void openServerConfigs(@Nullable Object server) {
        if (!FabricLoader.getInstance().isModLoaded("forgeconfigapiport")) {
            return;
        }
        try {
            Class<?> start = LiveNames.findRunning(PORT_START, HostLists.class.getClassLoader());
            int opened = openUnopened(findTracker(start, Fields.findClassBytes(start)),
                    FabricLoader.getInstance().getConfigDir(), server == null ? null : askConfigFolder(start, server));
            if (opened > 0) {
                LOGGER.info("[Hotwire] {} configs registered since the world opened are opened", opened);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] the configs registered since the world opened could not be opened", e);
        }
    }

    static Path askConfigFolder(Class<?> start, Object server) throws ReflectiveOperationException {
        for (Method method : start.getDeclaredMethods()) {
            if (method.getName().equals("getServerConfigPath") && method.getParameterCount() == 1) {
                method.setAccessible(true);
                return (Path) method.invoke(null, server);
            }
        }
        throw new NoSuchMethodException(start.getName() + ".getServerConfigPath");
    }

    static Class<?> findTracker(Class<?> start, byte @Nullable [] bytes) throws ReflectiveOperationException {
        if (bytes != null) {
            for (MethodNode method : ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES).methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (method.name.equals("onServerStarting") && insn.getOpcode() == Opcodes.GETSTATIC
                            && ((FieldInsnNode) insn).name.equals("INSTANCE")) {
                        return LiveNames.findBeside(((FieldInsnNode) insn).owner.replace('/', '.'), start);
                    }
                }
            }
        }
        throw new NoSuchFieldException(start.getName() + ".onServerStarting reads no INSTANCE");
    }

    static int openUnopened(Class<?> tracker, Path configs, @Nullable Path ofWorld)
            throws ReflectiveOperationException {
        Field files = tracker.getDeclaredField("fileMap");
        files.setAccessible(true);
        List<Object> unopened = new ArrayList<>();
        for (Object config : ((Map<?, ?>) files.get(tracker.getField("INSTANCE").get(null))).values()) {
            if (config == null) {
                continue;
            }
            Field loaded = config.getClass().getDeclaredField("loadedConfig");
            loaded.setAccessible(true);
            if (loaded.get(config) == null) {
                unopened.add(config);
            }
        }
        for (Object config : unopened) {
            Method open = tracker.getDeclaredMethod("openConfig", config.getClass(), Path.class, Path.class);
            open.setAccessible(true);
            open.invoke(null, config, configs, ofWorld);
        }
        return unopened.size();
    }

    private static void addVoicePlugins(ClassLoader game, String id) {
        List<EntrypointContainer<Object>> entries = findEntrypoints("voicechat", id);
        if (entries.isEmpty() || !FabricLoader.getInstance().isModLoaded("voicechat")) {
            return;
        }
        try {
            Class<?> manager = LiveNames.findRunning(VOICE_PLUGINS, game);
            Object plugins = read(manager, "instance");
            Field list = manager.getDeclaredField("plugins");
            list.setAccessible(true);
            if (plugins == null || !(list.get(plugins) instanceof List<?> started)) {
                return;
            }
            List<Object> now = new ArrayList<>(started);
            Method initialize = LiveNames.findRunning(VOICE_PLUGIN, game).getMethod("initialize",
                    LiveNames.findRunning(VOICE_API, game));
            Object api = LiveNames.findRunning(VOICE_SERVER_API, game).getField("INSTANCE").get(null);
            for (EntrypointContainer<Object> entry : entries) {
                Object plugin = entry.getEntrypoint();
                if (!now.contains(plugin)) {
                    now.add(plugin);
                    initialize.invoke(plugin, api);
                }
            }
            list.set(plugins, now);
            Method gather = manager.getDeclaredMethod("gatherEvents");
            gather.setAccessible(true);
            gather.invoke(plugins);
            LOGGER.info("[Hotwire] {}'s voice chat plugin is in Simple Voice Chat", id);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {}'s voice chat plugin could not join Simple Voice Chat; it does after a restart",
                    id, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void addWalksyConfigs(ClassLoader game, String id) {
        List<EntrypointContainer<Object>> entries = findEntrypoints("walksylib", id);
        if (entries.isEmpty() || !FabricLoader.getInstance().isModLoaded("walksylib")) {
            return;
        }
        try {
            Class<?> library = LiveNames.findRunning(WALKSY, game);
            Object lib = library.getMethod("getInstance").invoke(null);
            Object list = library.getMethod("getModEntryPointList").invoke(lib);

            if ((boolean) list.getClass().getMethod("contains", String.class).invoke(list, id)) {
                return;
            }
            Class<?> config = LiveNames.findRunning(WALKSY_CONFIG, game);
            Class<?> mod = LiveNames.findRunning(WALKSY_MOD, game);
            for (EntrypointContainer<Object> entry : entries) {
                Object its = LiveNames.findRunning(WALKSY_API, game).getMethod("getConfig")
                        .invoke(entry.getEntrypoint());
                Object listed = mod.getConstructor(ModContainer.class, config).newInstance(entry.getProvider(), its);
                ((List<Object>) list.getClass().getMethod("getMods").invoke(list)).add(listed);
                call(library, lib, "serverOptOuts", "register", mod, listed);
                if (its != null) {
                    config.getMethod("load").invoke(its);
                    Supplier<Object> source = () -> its;
                    call(library, lib, "tickableOptions", "add", Supplier.class, source);
                    Object spaces = readOf(library, lib, "hudSpaces");
                    spaces.getClass().getMethod("registerFrom", String.class, config).invoke(spaces, id, its);
                }
            }
            LOGGER.info("[Hotwire] {}'s settings are in WalksyLib", id);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {}'s settings could not join WalksyLib; they do after a restart", id, e);
        }
    }

    private static void call(Class<?> owner, Object holder, String field, String method, Class<?> takes, Object value)
            throws ReflectiveOperationException {
        Object part = readOf(owner, holder, field);
        part.getClass().getMethod(method, takes).invoke(part, value);
    }

    private static Object readOf(Class<?> owner, Object holder, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(holder);
    }

    static Class<?> findLibJf(String name, ClassLoader game) throws ClassNotFoundException {
        try {
            return LiveNames.findRunning("dev." + name, game);
        } catch (ClassNotFoundException e) {
            return LiveNames.findRunning("io.gitlab." + name, game);
        }
    }

    @SuppressWarnings("unchecked")
    private static void addLibJfConfigs(ClassLoader game, String id) {
        if (!FabricLoader.getInstance().isModLoaded("libjf-config-core-v2")) {
            return;
        }
        try {
            for (EntrypointContainer<Object> entry : findEntrypoints("libjf:config", id)) {
                if (((Set<String>) findLibJf(LIBJF_REGISTERED, game).getField("REGISTERED_MODS").get(null))
                        .add(id)) {
                    Class<?> dsl = findLibJf(LIBJF_DSL, game);
                    findLibJf(LIBJF_CONFIG, game).getMethod("register", findLibJf(LIBJF_DSL
                            + "$Defaulted", game)).invoke(entry.getEntrypoint(), dsl.getMethod("create",
                            String.class).invoke(null, id));
                    LOGGER.info("[Hotwire] {}'s config is registered with LibJF", id);
                }
            }
            for (EntrypointContainer<Object> entry : findEntrypoints("libjf:config_naming", id)) {
                Object naming = entry.getEntrypoint();
                Object name = findLibJf(LIBJF_NAMING, game).getMethod("getId").invoke(naming);
                ((Map<Object, Object>) read(findLibJf(LIBJF_NAMINGS, game), "NAMINGS")).put(name, naming);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {}'s LibJF config could not be registered; it is there after a restart", id, e);
        }
    }

    private static void listInMenu(ClassLoader game, String id, ModContainer container) {
        Class<?> menu = find(game, MENU);
        if (menu == null) {
            return;
        }
        try {
            Map<String, Object> mods = readMap(menu, "MODS");
            if (mods.containsKey(id)) {
                return;
            }
            Object mod = LiveNames.findRunning(MENU_MOD, game).getConstructor(ModContainer.class, Set.class)
                    .newInstance(container, Set.of());
            mods.put(id, mod);
            Object parentId = mod.getClass().getMethod("getParent").invoke(mod);
            String declared = String.valueOf(parentId);
            Object parent = parentId == null || id.equals(parentId) ? null : findParent(mods, declared,
                    LiveNames.findCopiesOf(declared), FabricLoader.getInstance()::isModLoaded);
            if (parent == null) {
                readMap(menu, "ROOT_MODS").put(id, mod);
            } else {
                LiveNames.findRunning(MULTIMAP, game).getMethod("put", Object.class, Object.class)
                        .invoke(read(menu, "PARENT_MAP"), parent, mod);
            }
            Class<?> api = LiveNames.findRunning(MENU_API, game);
            boolean screen = addScreens(menu, api, findNoScreen(game), id, makeEntrypoints("modmenu", id, api));
            menu.getMethod("clearModCountCache").invoke(null);
            LOGGER.info("[Hotwire] {} is listed in Mod Menu{}", id, screen ? ", with its config screen" : "");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] {} could not be listed in Mod Menu; it shows there after a restart", id, e);
        }
    }

    private static Collection<?> getChildren(Class<?> menu, ClassLoader game) throws ReflectiveOperationException {
        return (Collection<?>) LiveNames.findRunning(MULTIMAP, game).getMethod("values")
                .invoke(read(menu, "PARENT_MAP"));
    }

    private static void moveUnderParent(Class<?> menu, ClassLoader game, String id)
            throws ReflectiveOperationException {
        Map<String, Object> roots = readMap(menu, "ROOT_MODS");
        Object mod = roots.get(id);
        Object parentId = mod == null ? null : mod.getClass().getMethod("getParent").invoke(mod);
        if (mod == null || parentId == null || id.equals(parentId)) {
            return;
        }
        String declared = String.valueOf(parentId);
        Object parent = findParent(readMap(menu, "MODS"), declared, LiveNames.findCopiesOf(declared),
                FabricLoader.getInstance()::isModLoaded);
        if (parent != null) {
            roots.remove(id);
            LiveNames.findRunning(MULTIMAP, game).getMethod("put", Object.class, Object.class)
                    .invoke(read(menu, "PARENT_MAP"), parent, mod);
        }
    }

    static @Nullable Object findParent(Map<String, Object> mods, String declared, List<String> copies,
            Predicate<String> isLoaded) {
        for (String copy : copies) {
            Object found = isLoaded.test(copy) ? mods.get(copy) : null;
            if (found != null) {
                return found;
            }
        }
        return mods.get(declared);
    }

    private static @Nullable Class<?> findNoScreen(ClassLoader game) {
        try {
            return LiveNames.findRunning(MENU_NO_SCREEN, game);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    static boolean addScreens(Class<?> menu, Class<?> api, @Nullable Class<?> noScreen, String id, List<Object> made)
            throws ReflectiveOperationException {
        Map<String, Object> factories = readMap(menu, "configScreenFactories");
        List<Object> apis = (List<Object>) read(menu, "apiImplementations");
        boolean own = false;
        for (Object one : made) {
            Object factory = api.getMethod("getModConfigScreenFactory").invoke(one);
            if (factory != null && (noScreen == null || !noScreen.isInstance(factory))) {
                factories.put(id, factory);
                own = true;
            }
            if (api.getMethod("getProvidedConfigScreenFactories").invoke(one) instanceof Map<?, ?> more) {
                more.forEach((key, value) -> factories.putIfAbsent(String.valueOf(key), value));
            }
            if (!apis.contains(one)) {
                apis.add(one);
            }
        }
        return own;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> makeEntrypoints(String key, String id, Class<?> type) {
        List<Object> made = new ArrayList<>();
        for (Object entry : FabricLoader.getInstance().getEntrypointContainers(key, (Class) type)) {
            EntrypointContainer<?> one = (EntrypointContainer<?>) entry;
            if (one.getProvider().getMetadata().getId().equals(id)) {
                made.add(one.getEntrypoint());
            }
        }
        return made;
    }

    private static void addSodiumPages(ClassLoader game, String id) {
        Class<?> manager = find(game, SODIUM);
        if (manager == null) {
            return;
        }
        for (EntrypointContainer<Object> entry : findEntrypoints(SODIUM_KEY, id)) {
            try {
                if (manager.getField("CONFIG").get(null) == null) {
                    return;
                }
                Object made = entry.getEntrypoint();
                manager.getMethod("registerConfigEntryPoint", Supplier.class, String.class)
                        .invoke(null, (Supplier<Object>) () -> made, id);
                PAGES_DUE.add(id);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                tellNoPage(id, e);
            }
        }
    }

    public static void buildDuePages() {
        for (String id : List.copyOf(PAGES_DUE)) {
            PAGES_DUE.remove(id);
            if (LoaderModList.isHidden(id) || !FabricLoader.getInstance().isModLoaded(id)) {
                continue;
            }
            try {
                Set<String> replaced = FabricLoader.getInstance().getModContainer(id)
                        .map(container -> Set.copyOf(container.getMetadata().getProvides())).orElse(Set.of());
                if (SodiumSettingsPages.buildAgain(replaced)) {
                    LOGGER.info("[Hotwire] {}'s page is in Sodium's video settings", id);
                } else {
                    LOGGER.warn("[Hotwire] {}'s page could not join Sodium's video settings; it shows there after a"
                            + " restart", id);
                }
            } catch (RuntimeException | LinkageError e) {
                tellNoPage(id, e);
            }
        }
    }

    private static void tellNoPage(String id, Throwable thrown) {
        String missing = findMissingOwnClass(id, thrown);
        if (missing != null) {
            LOGGER.info("[Hotwire] {} names a page for Sodium's video settings, {}, that its jar does not have; Sodium"
                    + " cannot show it, at a launch either", id, missing);
            return;
        }
        LOGGER.warn("[Hotwire] {}'s page could not join Sodium's video settings; it shows there after a restart", id,
                thrown);
    }

    static @Nullable String findMissingOwnClass(String id, Throwable thrown) {
        if (!(Causes.findInnermost(thrown) instanceof ClassNotFoundException absent)) {
            return null;
        }
        String name = String.valueOf(absent.getMessage()).strip();
        boolean inJar = FabricLoader.getInstance().getModContainer(id)
                .flatMap(container -> container.findPath(name.replace('.', '/') + ".class")).isPresent();
        return inJar ? null : name;
    }

    private static List<EntrypointContainer<Object>> findEntrypoints(String key, String id) {
        return FabricLoader.getInstance().getEntrypointContainers(key, Object.class).stream()
                .filter(entry -> entry.getProvider().getMetadata().getId().equals(id)).toList();
    }

    private static @Nullable Class<?> find(ClassLoader game, String name) {
        if (!FabricLoader.getInstance().isModLoaded(name.startsWith("com.terraformersmc") ? "modmenu" : "sodium")) {
            return null;
        }
        try {
            return LiveNames.findRunning(name, game);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Object read(Class<?> owner, String field) throws ReflectiveOperationException {
        Field found = owner.getDeclaredField(field);
        found.setAccessible(true);
        return found.get(null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMap(Class<?> owner, String field) throws ReflectiveOperationException {
        return (Map<String, Object>) read(owner, field);
    }
}
