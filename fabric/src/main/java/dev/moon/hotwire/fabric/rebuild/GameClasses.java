package dev.moon.hotwire.fabric.rebuild;

import dev.moon.hotwire.add.FailedAddJars;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.fabric.add.LivePlugins;
import dev.moon.hotwire.fabric.registration.WorldSetMoment;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jvm.PrivateField;
import dev.moon.hotwire.rebuild.KnotInternals;
import dev.moon.hotwire.rebuild.PreMixinReads;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.switching.SwitchApplier;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTracker;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.packs.PackResources;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.saveddata.SavedData;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class GameClasses implements SwitchApplier.Game {
    private final Map<String, byte[]> updatedConfigs = new ConcurrentHashMap<>();
    private final KnotInternals knot;
    private final ClassLoader game;
    private final Map<String, SoftReference<byte[]>> originals = new ConcurrentHashMap<>();

    public GameClasses(KnotInternals knot, ClassLoader game) {
        this.knot = knot;
        this.game = game;
    }

    @Override
    public @Nullable Class<?> findLoaded(String internalName) {
        if (!this.knot.isLoaded(internalName)) {
            return null;
        }
        try {
            return Class.forName(internalName.replace('/', '.'), false, this.game);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    public @Nullable Class<?> findLoadedNamed(String name) {
        Class<?> type = name.contains("/") ? null : this.findLoaded(name.replace('.', '/'));
        if (type != null || !(name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("com.sun."))) {
            return type;
        }
        try {
            return Class.forName(name, false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    @Override
    public boolean hasLivePlugin(String config) {
        return LivePluginShapes.has(config);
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
    }

    @Override
    public byte @Nullable [] findOriginalBytes(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] bytes = retained == null ? null : retained.get();
        if (bytes == null) {
            bytes = this.knot.findPreMixinBytes(internalName, this.findLoaded(internalName));
            if (bytes == null) {
                bytes = fallback.apply(internalName);
            }
            if (bytes != null) {
                this.originals.put(internalName, new SoftReference<>(bytes));
            }
        }
        return FailedAddJars.removeHiddenInterfaces(bytes);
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

    public byte @Nullable [] readOriginalBytes(String internalName) {
        SoftReference<byte[]> retained = this.originals.get(internalName);
        byte[] bytes = retained == null ? null : retained.get();
        if (bytes == null) {
            bytes = this.knot.findPreMixinBytes(internalName, this.findLoaded(internalName));
        }
        if (bytes == null) {
            bytes = fallback.apply(internalName);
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
        try (InputStream in = this.game.getResourceAsStream(config)) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public String getSide() {
        return FabricLoader.getInstance().getEnvironmentType().name();
    }

    private static final int LONG_LIVED_DEPTH = 4;
    private static final List<Class<?>> WORLD_OBJECTS = List.of(Entity.class, BlockEntity.class, Level.class,
            ChunkAccess.class, ChunkHolder.class, ChunkMap.class, LevelChunkSection.class, ChunkSource.class,
            DistanceManager.class, ChunkTracker.class, IOWorker.class, LevelLightEngine.class, MinecraftServer.class,
            ServerGamePacketListenerImpl.class, ClientPacketListener.class, MultiPlayerGameMode.class);

    private static final List<Class<?>> WORLD_ROOTS = List.of(Level.class, MinecraftServer.class,
            ClientPacketListener.class, MultiPlayerGameMode.class, Entity.class);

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

        MinecraftServer server = client.getSingleplayerServer();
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
        for (Class<?> root : WORLD_OBJECTS) {
            if (root.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean isSavedWithWorld(Class<?> type) {
        return Entity.class.isAssignableFrom(type) || BlockEntity.class.isAssignableFrom(type)
                || SavedData.class.isAssignableFrom(type);
    }

    @Override
    public boolean isMadeByReload(Class<?> type) {
        return Spellings.isCompiledPipeline(type) || PackResources.class.isAssignableFrom(type);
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

        ClientPacketListener connection = client.getConnection();
        if (connection != null) {
            found.add(connection);
        }
        return found;
    }

    private static boolean isWorldRoot(Class<?> type) {
        for (Class<?> root : WORLD_ROOTS) {
            if (root.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    public static Set<String> getStartupMethods(String internalName) {
        return switch (internalName) {
            case "com/mojang/blaze3d/systems/RenderSystem" -> Set.of("initRenderer");

            case "net/minecraft/client/main/Main" -> Set.of("main");
            case Spellings.MINECRAFT_CLASS -> Spellings.LOAD_FINISHED_METHODS;

            case Spellings.OPTIONS_CLASS -> Spellings.OPTIONS_LOAD_METHODS;
            default -> Set.of();
        };
    }

    public static Set<String> getLoadFinishedMethods(String internalName) {
        return internalName.equals(Spellings.MINECRAFT_CLASS) ? Spellings.LOAD_FINISHED_METHODS : Set.of();
    }

    public static Set<String> getJoinMethods(String internalName) {
        Minecraft client = Minecraft.getInstance();
        if (client.getConnection() == null) {
            return Set.of();
        }
        if (internalName.equals(Spellings.MINECRAFT_CLASS)) {
            return client.level == null ? Set.of() : Set.of(WorldSetMoment.NAME);
        }
        return internalName.equals(Spellings.PACKET_LISTENER_CLASS) ? Spellings.JOIN_METHODS : Set.of();
    }

    @Override
    public boolean isInWorld() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null || client.getSingleplayerServer() != null;
    }
}
