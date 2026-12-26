package dev.moon.hotwire.fabric.rebuild;

import com.google.common.collect.Sets;
import dev.moon.hotwire.add.FailedAddJars;
import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.fabric.add.LivePlugins;
import dev.moon.hotwire.fabric.registration.WorldSetMoment;
import dev.moon.hotwire.fabric.version.AddedFeatureRenderers;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jvm.PrivateField;
import dev.moon.hotwire.rebuild.KnotInternals;
import dev.moon.hotwire.rebuild.PreMixinReads;
import dev.moon.hotwire.redefine.ConstructedFields;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.InitHookRuns;
import dev.moon.hotwire.redefine.StaticCalls;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.switching.SwitchApplier;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
//? if >=1.21.4 {
import net.minecraft.client.ClientBootstrap;
//?}
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
//? if >=1.21.10 {
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
//?}
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.packs.PackResources;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

public final class GameClasses implements SwitchApplier.Game {
    private static final Logger LOGGER = LoggerFactory.getLogger(GameClasses.class);

    private static volatile @Nullable List<String> makingOrder;
    private static volatile @Nullable Map<String, Set<String>> clientLists;

    private final Map<String, byte[]> updatedConfigs = new ConcurrentHashMap<>();
    private final KnotInternals knot;
    private final ClassLoader game;

    private final Function<String, byte @Nullable []> made;

    private final BiFunction<String, byte[], byte[]> aimed;
    private final Map<String, SoftReference<byte[]>> originals = new ConcurrentHashMap<>();

    private final AtomicLong forgets = new AtomicLong();

    public GameClasses(KnotInternals knot, ClassLoader game, Function<String, byte @Nullable []> made,
            BiFunction<String, byte[], byte[]> aimed) {
        this.knot = knot;
        this.game = game;
        this.made = made;
        this.aimed = aimed;
    }

    @Override

    public @Nullable Class<?> findLoaded(String internalName) {
        return this.knot.findLoadedClass(internalName.replace('/', '.'));
    }

    public boolean isLoadedNamed(String name) {
        return this.knot.findLoadedClass(name) != null;
    }

    public @Nullable Class<?> findLoadedNamed(String name) {
        return this.knot.findLoadedNamed(name);
    }

    @Override
    public boolean hasLivePlugin(String config) {
        return LivePluginShapes.has(config);
    }

    @Override
    public @Nullable Boolean askPlugin(String config, String target, String mixin) {
        return LivePluginShapes.ask(config, target, mixin);
    }

    @Override
    public String findModId(String id) {
        ModContainer mod = LoaderModList.findContainer(id);
        return mod == null ? id : mod.getMetadata().getId();
    }

    @Override
    public Set<String> findMixinExtensions() {
        return MixinInternals.findModExtensions();
    }

    @Override
    public @Nullable Set<String> findPluginAnswers(String config) {
        return this.updatedConfigs.containsKey(config) ? null : LivePlugins.findAnswers(config);
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean isRegistryEntry(Object value) {
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            if (((Registry<Object>) registry).getResourceKey(value).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static volatile Function<String, byte @Nullable []> fallback = name -> null;

    public static void setOriginalsFallback(Function<String, byte @Nullable []> reader) {
        fallback = reader;
    }

    @Override
    public void forgetOriginalBytes() {
        this.originals.clear();
        this.forgets.incrementAndGet();
    }

    @Override
    public long getOriginalsVersion() {
        return this.forgets.get() + FailedAddJars.getVersion();
    }

    @Override
    public byte @Nullable [] findOriginalBytes(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] bytes = retained == null ? null : retained.get();
        if (bytes == null) {
            bytes = this.readFresh(internalName);
            if (bytes != null) {
                this.originals.put(internalName, new SoftReference<>(bytes));
            }
        }
        return FailedAddJars.removeHiddenInterfaces(bytes);
    }

    private byte @Nullable [] readFresh(String internalName) {
        byte[] read = this.readSource(internalName);
        return read == null || read.length == 0 ? read : this.aimed.apply(internalName, read);
    }

    private byte @Nullable [] readSource(String internalName) {
        byte[] loader = this.knot.findPreMixinBytes(internalName, this.findLoaded(internalName));
        if (loader != null && loader.length > 0) {
            return loader;
        }
        byte[] jar = fallback.apply(internalName);
        if (jar != null && (jar.length > 0 || loader == null)) {
            return jar;
        }
        return loader != null ? loader : this.made.apply(internalName);
    }

    public boolean isReadAsFiled(String internalName) {
        return this.knot.isReadAsFiled(internalName);
    }

    public byte @Nullable [] readPoolBytes(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] known = retained == null ? null : retained.get();
        if (known != null) {
            return known;
        }
        byte[] file = this.knot.findSamePoolBytes(internalName, this.findLoaded(internalName));
        return file != null ? file : this.readOriginalBytes(internalName);
    }

    @Override
    public byte @Nullable [] readOriginalBytes(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] bytes = retained == null ? null : retained.get();
        if (bytes == null) {
            bytes = this.readFresh(internalName);
        }
        return FailedAddJars.removeHiddenInterfaces(bytes);
    }

    @Override
    public byte @Nullable [] findClassFile(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] known = retained == null ? null : retained.get();
        if (known != null) {
            return known;
        }
        Class<?> loaded = this.findLoaded(internalName);
        byte[] raw = loaded == null ? null : PreMixinReads.readFile(internalName, loaded);
        return raw != null ? raw : this.findOriginalBytes(internalName);
    }

    @Override
    public Map<String, byte[]> useConfigs(Map<String, byte[]> configs) {
        Map<String, byte[]> before = new HashMap<>();
        configs.keySet().forEach(name -> {
            byte[] used = this.updatedConfigs.get(name);
            if (used != null) {
                before.put(name, used);
            }
        });
        this.updatedConfigs.putAll(configs);
        return before;
    }

    @Override
    public Runnable dropLaunchMixins(Set<String> configs) {
        return MixinInternals.dropMixinsOf(configs);
    }

    @Override
    public void restoreConfigs(Set<String> names, Map<String, byte[]> before) {
        names.forEach(this.updatedConfigs::remove);
        this.updatedConfigs.putAll(before);
    }

    @Override
    public @Nullable String findPluginRefmap(String config) {
        String asked = LivePlugins.findRefmap(config);
        if (asked != null) {
            return asked;
        }
        for (IMixinConfig live : MixinInternals.findLiveConfigs()) {
            if (live.getName().equals(config)) {
                try {
                    String named = PrivateField.of(live.getClass(), "refMapperConfig").get(live, String.class);
                    return named == null || named.equals(DEFAULT_REFMAP) ? null : named;
                } catch (RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static final String DEFAULT_REFMAP = "mixin.refmap.json";

    @Override
    public @Nullable Set<String> findLaunchMixinsOf(String config, String target) {
        for (IMixinConfig live : MixinInternals.findLiveConfigs()) {
            if (live.getName().equals(config)) {
                try {
                    Object known = PrivateField.of(live.getClass(), "mixinMapping").get(live, Map.class)
                            .get(target.replace('/', '.'));
                    Set<String> names = new TreeSet<>();
                    if (known instanceof List<?> mixins) {
                        for (Object mixin : mixins) {
                            if (mixin instanceof IMixinInfo info) {
                                names.add(info.getClassName());
                            }
                        }
                    }
                    return names;
                } catch (RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    @Override
    public byte @Nullable [] findConfigBytes(String config) {
        byte[] updated = this.updatedConfigs.get(config);
        if (updated != null) {
            return updated;
        }
        try {
            return readResource(config);
        } catch (IllegalStateException closed) {
            return readResource(config);
        }
    }

    private byte @Nullable [] readResource(String name) {
        InputStream found = this.game.getResourceAsStream(name);
        try (InputStream in = found != null ? found : MixinService.getService().getResourceAsStream(name)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            LOGGER.info("[Hotwire] {} could not be read from the game's jars: {}", name, e.toString());
            return null;
        }
    }

    @Override
    public String getSide() {
        return FabricLoader.getInstance().getEnvironmentType().name();
    }

    private static final int LONG_LIVED_DEPTH = 4;
    private static final Set<String> WORLD_OBJECTS = Set.of(
            "net.minecraft.world.entity.Entity", "net.minecraft.class_1297",
            "net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.class_2586",
            "net.minecraft.world.level.Level", "net.minecraft.class_1937",
            "net.minecraft.world.level.chunk.ChunkAccess", "net.minecraft.class_2791",
            "net.minecraft.server.level.ChunkHolder", "net.minecraft.class_3193",
            "net.minecraft.server.level.ChunkMap", "net.minecraft.class_3898",
            "net.minecraft.world.level.chunk.LevelChunkSection", "net.minecraft.class_2826",
            "net.minecraft.world.level.chunk.ChunkSource", "net.minecraft.class_2802",
            "net.minecraft.server.level.DistanceManager", "net.minecraft.class_3204",
            "net.minecraft.server.level.ChunkTracker", "net.minecraft.class_3196",
            "net.minecraft.world.level.chunk.storage.IOWorker", "net.minecraft.class_4698",
            "net.minecraft.world.level.lighting.LevelLightEngine", "net.minecraft.class_3568",
            "net.minecraft.server.MinecraftServer",
            "net.minecraft.server.network.ServerGamePacketListenerImpl", "net.minecraft.class_3244",
            "net.minecraft.client.multiplayer.ClientPacketListener", "net.minecraft.class_634",
            "net.minecraft.client.multiplayer.MultiPlayerGameMode", "net.minecraft.class_636");

    private static final Set<String> WORLD_ROOTS = Set.of(
            "net.minecraft.world.level.Level", "net.minecraft.class_1937",
            "net.minecraft.server.MinecraftServer",
            "net.minecraft.client.multiplayer.ClientPacketListener", "net.minecraft.class_634",
            "net.minecraft.client.multiplayer.MultiPlayerGameMode", "net.minecraft.class_636",
            "net.minecraft.world.entity.Entity", "net.minecraft.class_1297");

    private static final Set<String> SAVED_WITH_WORLD = Set.of(
            "net.minecraft.world.entity.Entity", "net.minecraft.class_1297",
            "net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.class_2586",
            "net.minecraft.world.level.saveddata.SavedData", "net.minecraft.class_18");

    private static final Set<String> SERVER = Set.of("net.minecraft.server.MinecraftServer");
    private static final String SERVER_CLASS = "net/minecraft/server/MinecraftServer";

    public static boolean isServer(Class<?> type) {
        return isBelow(type, SERVER);
    }

    public static @Nullable MinecraftServer findServer(Minecraft client) {
        Object server = client.getSingleplayerServer();
        return (MinecraftServer) server;
    }

    public static List<String> findMisnamed(List<Class<?>> objects, List<Class<?>> roots, List<Class<?>> saved,
            List<Class<?>> server) {
        List<String> wrong = new ArrayList<>();
        findMisnamed(objects, WORLD_OBJECTS, "world objects", wrong);
        findMisnamed(roots, WORLD_ROOTS, "world roots", wrong);
        findMisnamed(saved, SAVED_WITH_WORLD, "saved with the world", wrong);
        findMisnamed(server, SERVER, "server", wrong);
        return wrong;
    }

    private static void findMisnamed(List<Class<?>> types, Set<String> names, String what, List<String> wrong) {
        for (Class<?> type : types) {
            if (!names.contains(type.getName())) {
                wrong.add(type.getName() + " is not among the " + what);
            }
            if (type.isInterface()) {
                wrong.add(type.getName() + " is an interface");
            }
        }
    }

    private static boolean isBelow(Class<?> type, Set<String> classes) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            if (classes.contains(at.getName())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isMadeOnce(Class<?> type) {
        if (type == Minecraft.class) {
            return true;
        }
        Minecraft client = Minecraft.getInstance();
        for (Field field : Minecraft.class.getDeclaredFields()) {
            if (Modifier.isFinal(field.getModifiers()) && !Modifier.isStatic(field.getModifiers())
                    && !field.getType().isPrimitive() && field.getType().isAssignableFrom(type)
                    && field.getType() != Object.class) {
                try {
                    field.setAccessible(true);
                    if (type.isInstance(field.get(client))) {
                        return true;
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                }
            }
        }
        return false;
    }

    @Override
    public boolean isKnownAlive(Class<?> type) {
        Minecraft client = Minecraft.getInstance();
        if (type.isInstance(client.getSingleplayerServer()) || type.isInstance(client.level)
                || type.isInstance(client.particleEngine) || type.isInstance(client.levelRenderer)
                || type.isInstance(client.gameRenderer) || type.isInstance(client.player)) {
            return true;
        }

        ClientLevel level = client.level;
        if (level != null && (type.isInstance(level.getChunkSource()) || type.isInstance(level.getLightEngine())
                || (type.isAssignableFrom(LevelChunk.class) && level.getChunkSource().getLoadedChunksCount() > 0))) {
            return true;
        }

        MinecraftServer server = findServer(client);
        return server != null && server.getAllLevels().iterator().hasNext()
                && (type.isAssignableFrom(ChunkMap.class) || type.isAssignableFrom(DistanceManager.class));
    }

    @Override
    public @Nullable List<Object> findAllKnown(Class<?> type) {
        Minecraft client = Minecraft.getInstance();
        for (Object one : new Object[] {client.level, client.player, client.getConnection()}) {
            if (one != null && one.getClass() == type) {
                return List.of(one);
            }
        }
        return null;
    }

    @Override
    public boolean isWorldObject(Class<?> type) {
        return isBelow(type, WORLD_OBJECTS);
    }

    @Override
    public boolean isSavedWithWorld(Class<?> type) {
        return isBelow(type, SAVED_WITH_WORLD);
    }

    @Override
    public boolean isMadeByReload(Class<?> type) {
        return Spellings.isCompiledPipeline(type) || PackResources.class.isAssignableFrom(type);
    }

    @Override
    public boolean isBakedByReload(Class<?> type) {
        return type == ModelPart.Cube.class || type == ModelPart.class;
    }

    private static final class NeverReloaded {
        private static final List<Class<?>> TYPES = List.of(GuiEventListener.class, Container.class,
                AbstractContainerMenu.class, CommandSourceStack.class, PlayerChatMessage.class, ItemStack.class,
                Connection.class, PacketListener.class, Packet.class, Item.Properties.class,
                BlockBehaviour.Properties.class

                //? if >=1.21.10 {
                , EntityRenderState.class, BlockEntityRenderState.class, ItemStackRenderState.class,
                ItemStackRenderState.LayerRenderState.class
                //?}

                //? if <26.2 {
                /*, net.minecraft.client.renderer.MultiBufferSource.BufferSource.class
                *///?}
        );
    }

    @Override
    public boolean isNeverMadeByReload(Class<?> type) {
        return NeverReloaded.TYPES.stream().anyMatch(one -> one.isAssignableFrom(type));
    }

    public boolean isReachedFromWorld(String mod, List<String> frames) {
        for (String frame : frames) {
            int paren = frame.indexOf('(');
            String method = paren < 0 ? frame : frame.substring(0, paren);
            int slash = method.lastIndexOf('/');
            int dot = method.lastIndexOf('.');
            if (dot <= slash) {
                continue;
            }
            Class<?> type;
            try {
                type = Class.forName(method.substring(slash + 1, dot), false, this.game);
            } catch (ClassNotFoundException | LinkageError e) {
                continue;
            }
            if (!mod.equals(Owners.findModOf(type))) {
                return this.isWorldObject(type);
            }
        }
        return false;
    }

    public static List<Object> findLongLived() {
        Minecraft client = Minecraft.getInstance();
        List<Object> found = new ArrayList<>(List.of(client));
        found.addAll(Fields.findBelow(client, LONG_LIVED_DEPTH,
                type -> GameNames.isGame(type.getName()) && !isWorldRoot(type)));
        sortAsMade(client, found);

        ClientPacketListener connection = client.getConnection();
        if (connection != null) {
            found.add(connection);
        }

        found.addAll(AddedFeatureRenderers.listDispatchers());
        return found;
    }

    private static void sortAsMade(Minecraft client, List<Object> found) {
        List<String> order = getMakingOrder();
        IdentityHashMap<Object, Integer> places = new IdentityHashMap<>();
        places.put(client, -1);
        for (FieldSlots.Slot slot : Fields.getDeclared(Minecraft.class)) {
            int place = slot.isStatic() ? -1 : order.indexOf(slot.getName());
            try {
                Object held = place < 0 ? null : slot.get(client);
                if (held != null) {
                    places.putIfAbsent(held, place);
                }
            } catch (IllegalAccessException e) {
                LOGGER.debug("[Hotwire] {} could not be read for its place", slot.getName(), e);
            }
        }
        found.sort(Comparator.comparingInt(object -> places.getOrDefault(object, Integer.MAX_VALUE)));
    }

    private static List<String> getMakingOrder() {
        List<String> order = makingOrder;
        if (order == null) {
            try (InputStream file = Minecraft.class.getResourceAsStream(
                    "/" + Minecraft.class.getName().replace('.', '/') + ".class")) {
                order = file == null ? List.of() : ConstructedFields.findStoreOrder(file.readAllBytes());
            } catch (IOException e) {
                LOGGER.debug("[Hotwire] the game's class could not be read for the order it makes things in", e);
                order = List.of();
            }
            makingOrder = order;
        }
        return order;
    }

    public static List<Object> findHeldByWorld() {
        Minecraft client = Minecraft.getInstance();
        Predicate<Class<?>> isOwn = type -> GameNames.isGame(type.getName()) && !isWorldRoot(type);
        List<Object> held = new ArrayList<>();
        Object player = client.player;
        if (player != null) {
            held.addAll(Fields.findBelow(player, 2, isOwn));
        }
        for (Object root : new @Nullable Object[] {findServer(client), client.getConnection()}) {
            if (root != null) {
                held.addAll(Fields.findBelow(root, 1, isOwn));
            }
        }
        return held;
    }

    private static boolean isWorldRoot(Class<?> type) {
        return isBelow(type, WORLD_ROOTS);
    }

    public static Set<String> getStartupMethods(String internalName) {
        return switch (internalName) {
            case "com/mojang/blaze3d/systems/RenderSystem" -> Set.of("initRenderer");

            case "net/minecraft/client/main/Main" -> Set.of("main");

            case Spellings.MINECRAFT_CLASS -> Sets.union(Spellings.LOAD_FINISHED_METHODS,
                    Spellings.GAME_LOOP_METHODS);

            case Spellings.OPTIONS_CLASS -> Spellings.OPTIONS_LOAD_METHODS;
            default -> {
                Set<String> lists = getClientLists().getOrDefault(internalName, Set.of());
                yield lists.isEmpty() ? getWorldHandedOn(internalName) : lists;
            }
        };
    }

    private static Set<String> getWorldHandedOn(String internalName) {
        return Minecraft.getInstance().level == null ? Set.of() : WorldSetMoment.getHandedOn(internalName);
    }

    private static Map<String, Set<String>> getClientLists() {
        Map<String, Set<String>> lists = clientLists;
        if (lists == null) {
            lists = Map.of();
            //? if >=1.21.4 {
            try (InputStream file = ClientBootstrap.class.getResourceAsStream(
                    "/" + ClientBootstrap.class.getName().replace('.', '/') + ".class")) {
                lists = file == null ? Map.of() : StaticCalls.find(file.readAllBytes());
            } catch (IOException e) {
                LOGGER.debug("[Hotwire] the client's start could not be read for the lists it fills", e);
            }
            //?}
            clientLists = lists;
        }
        return lists;
    }

    public static Set<String> getLoadFinishedMethods(String internalName) {
        return internalName.equals(Spellings.MINECRAFT_CLASS) ? Spellings.LOAD_FINISHED_METHODS : Set.of();
    }

    public static Set<String> getJoinMethods(String internalName) {
        Minecraft client = Minecraft.getInstance();
        if (internalName.equals(SERVER_CLASS)) {
            Object server = client.getSingleplayerServer();
            return InitHookRuns.isAdding() && server != null ? Spellings.SERVER_LOOP_METHODS : Set.of();
        }
        if (client.getConnection() == null) {
            return Set.of();
        }
        if (internalName.equals(Spellings.MINECRAFT_CLASS)) {
            return client.level == null ? Set.of() : Set.of(WorldSetMoment.NAME);
        }
        return internalName.equals(Spellings.PACKET_LISTENER_CLASS) ? Spellings.JOIN_METHODS
                : getWorldHandedOn(internalName);
    }

    @Override
    public boolean isInWorld() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null || client.getSingleplayerServer() != null;
    }
}
