package dev.moon.hotwire.fabric;

import dev.moon.hotwire.fabric.add.OpenRegistries;
import dev.moon.hotwire.fabric.add.WorldReopen;
import dev.moon.hotwire.fabric.mixin.core.fabric.base.event.ArrayBackedEventAccessor;
import dev.moon.hotwire.fabric.mixin.core.world.item.CreativeModeTabsAccessor;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.registration.ContentRemovals;
import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.registration.InternedKeys;
import dev.moon.hotwire.fabric.registration.LevelEntities;
import dev.moon.hotwire.fabric.registration.NetworkHandlers;
import dev.moon.hotwire.fabric.registration.RegisteredContent;
import dev.moon.hotwire.fabric.screen.HoldFrame;
import dev.moon.hotwire.fabric.screen.WebLinks;
import dev.moon.hotwire.fabric.version.GameColors;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.seam.Game;
import dev.moon.hotwire.seam.GameTables;
import dev.moon.hotwire.seam.Reloads;
import dev.moon.hotwire.seam.SharedChange;
import io.netty.channel.Channel;
import java.nio.file.Path;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.status.StatusProtocols;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.SimpleReloadInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.StateHolder;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

public final class GameSide implements Game {
    private static final StackWalker STACK = StackWalker.getInstance();

    private static final String RELOAD_TASKS = SimpleReloadInstance.class.getName();
    private static final Set<Class<?>> PACKET_LISTS = Set.of(HandshakeProtocols.class, StatusProtocols.class,
            LoginProtocols.class, ConfigurationProtocols.class, GameProtocols.class);
    private final GameReloads reloads = new GameReloads();

    @Override
    public int findBitsOf(Class<?> type) {
        int bits = 0;
        if (Registry.class.isAssignableFrom(type)) {
            bits |= REGISTRY;
        }

        if (ModelManager.class.isAssignableFrom(type) || ArrayBackedEventAccessor.class.isAssignableFrom(type)
                || Holder.Reference.class.isAssignableFrom(type) || ClassInfo.class.isAssignableFrom(type)) {
            bits |= LEFT_TO_OTHERS;
        }
        if (Identifier.class.isAssignableFrom(type)) {
            bits |= ID;
        }
        if (ResourceKey.class.isAssignableFrom(type)) {
            bits |= KEY;
        }
        if (Entity.class.isAssignableFrom(type)) {
            bits |= ENTITY;
        }
        if (type == CreativeModeTab.class) {
            bits |= CREATIVE_TAB;
        }

        if (Level.class.isAssignableFrom(type) || Entity.class.isAssignableFrom(type)
                || StateHolder.class.isAssignableFrom(type) || Minecraft.class.isAssignableFrom(type) || GameClasses.isServer(type)
                || Channel.class.isAssignableFrom(type)) {
            bits |= NOT_ENTERED;
        }
        if (Packet.class.isAssignableFrom(type) || CustomPacketPayload.class.isAssignableFrom(type)
                || PACKET_LISTS.contains(type)
                || type == EntityDataSerializers.class) {
            bits |= NETWORK;
        }
        if (Screen.class.isAssignableFrom(type)) {
            bits |= SCREEN;
        }
        return bits;
    }

    @Override
    public @Nullable String findNamespaceOf(Object named) {
        if (named instanceof Identifier id) {
            return id.getNamespace();
        }
        return named instanceof ResourceKey<?> key ? InternedKeys.findIdOf(key).getNamespace() : null;
    }

    @Override
    public Object getRoot() {
        return Minecraft.getInstance();
    }

    @Override
    public @Nullable Object getWorld() {
        return Minecraft.getInstance().level;
    }

    @Override
    public <T> T reopenAround(Supplier<T> work, boolean byPlayer) throws InterruptedException {
        return WorldReopen.runAround(work, byPlayer);
    }

    @Override
    public <T> T closeAround(Supplier<T> work, boolean byPlayer, Predicate<T> staysClosed)
            throws InterruptedException {
        return WorldReopen.runAround(work, byPlayer, staysClosed);
    }

    @Override
    public Object getModelManager() {
        return Minecraft.getInstance().getModelManager();
    }

    @Override
    public List<Object> getEntities() {
        return LevelEntities.findAll();
    }

    @Override
    public List<Object> getPipelineObjects() {
        return NetworkHandlers.findPipelineObjects();
    }

    @Override
    public Set<Object> getRegistered() {
        return RegisteredContent.find();
    }

    @Override
    public IdentityHashMap<Object, String> findOutContent() {
        return ContentRemovals.findOut();
    }

    @Override
    public List<Object> findListsLeft(Collection<String> mods) {
        return GameParts.getPacks().findOwnLists(mods);
    }

    @Override
    public boolean isStoppedSound(@Nullable Object sound) {
        return GameParts.getSounds().isStopped(sound);
    }

    @Override
    public GameTables getTables() {
        return TABLES;
    }

    private static final GameTables TABLES = new GameTables() {
        @Override
        public boolean isPacketList(String className) {
            return PACKET_LISTS.stream().anyMatch(type -> Type.getInternalName(type).equals(className));
        }

        @Override
        public @Nullable Object findGameDefault(Object container, Object place) {
            Object color = GameColors.findDefault(container, place);
            return color != null ? color : TextureDefaults.findDefault(container, place);
        }

        @Override
        public void releaseGameDefault(Object made) {
            TextureDefaults.release(made);
        }

        @Override
        public boolean isByPlace(Object container) {
            return container instanceof NonNullList<?>;
        }

        @Override
        public boolean isDrawnIntoChunks(Object container) {
            return GameColors.isTable(container);
        }

        @Override
        public void redrawChunks(boolean anew) {
            //? if <26.1 {
            /*if (anew) {
                Minecraft game = Minecraft.getInstance();
                game.execute(() -> {
                    if (game.level != null) {
                        Spellings.markAllChanged(game);
                    }
                });
                return;
            }
            *///?}
            ChunkRedraw.run();
        }
    };

    @Override
    public Iterable<?> getCreativeTabs() {
        return BuiltInRegistries.CREATIVE_MODE_TAB;
    }

    @Override
    public void forgetCreativeTabItems() {
        CreativeModeTabsAccessor.hotwire$setCachedParameters(null);
    }

    @Override
    public boolean isOnGameThread() {
        return Minecraft.getInstance().isSameThread();
    }

    @Override
    public void runOnGame(Runnable work) {
        Minecraft.getInstance().execute(work);
    }

    static void playClick() {
        //? if >=26.4 {
        /*Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1, 0.25F));
        *///?} else {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
        //?}
    }

    @Override
    public String readClipboard() {
        String text = Minecraft.getInstance().keyboardHandler.getClipboard();
        return text == null ? "" : text;
    }

    @Override
    public void copyToClipboard(String text) {
        Minecraft game = Minecraft.getInstance();
        game.execute(() -> game.keyboardHandler.setClipboard(text));
    }

    @Override
    public int getFrameRate() {
        return Minecraft.getInstance().getFps();
    }

    @Override
    public double findServerTickMillis() {
        MinecraftServer server = GameClasses.findServer(Minecraft.getInstance());
        return server == null ? 0 : server.getAverageTickTimeNanos() / 1_000_000.0;
    }

    @Override
    public void openFolder(Path folder) {
        WebLinks.openFolder(folder);
    }

    @Override
    public String describeFlipKey() {
        return OpenKey.describeFlipKey();
    }

    @Override
    public void setFlipKey(int code) {
        OpenKey.setFlipKey(code);
    }

    @Override
    public void setOriginalsFallback(Function<String, byte @Nullable []> reader) {
        GameClasses.setOriginalsFallback(reader);
    }

    @Override
    public boolean isShippedUnderOtherNames() {
        return Spellings.isShippedUnderOtherNames();
    }

    @Override
    public void runOnGameAndWait(Runnable work) {
        GameHold.onGameAndWait(work);
    }

    @Override
    public Runnable hold() {
        return GameHold.begin(Minecraft.getInstance())::release;
    }

    @Override
    public @Nullable Runnable holdOrRefuse() {
        GameHold hold = GameHold.beginOrRefuse(Minecraft.getInstance());
        return hold == null ? null : hold::release;
    }

    @Override
    public void runUnheld(Runnable work) {
        GameHold.runUnheld(work);
    }

    @Override
    public boolean isHoldOverBudget() {
        return GameHold.isOverBudget();
    }

    @Override
    public <T> T runUnbudgeted(Supplier<T> work) {
        return GameHold.runUnbudgeted(work);
    }

    @Override
    public Runnable runAtNextHold(Runnable work) {
        GameParts.getHoldWork().runAtNextHold(work);
        return GameParts.getHoldWork()::dropNextHold;
    }

    @Override
    public Reloads getReloads() {
        return this.reloads;
    }

    @Override
    public void drawHoldFrame() {
        HoldFrame.drawIfDue();
    }

    @Override
    public Runnable openRegistries() {
        return OpenRegistries.open()::close;
    }

    @Override
    public boolean isGamePaused() {
        return GameHold.isGamePaused();
    }

    @Override
    public long countFrames() {
        return GameParts.getHoldWork().countFrames();
    }

    @Override
    public boolean runBeforeFrameAndWait(Runnable work, String what) {
        return GameHold.onGameBeforeFrameAndWait(work, what);
    }

    @Override
    public void runSoon(Runnable work) {
        ModViews.runSoon(work);
    }

    @Override
    public Optional<String> findReopenRefusal() {
        return WorldReopen.findRefusal();
    }

    @Override
    public boolean isWorldShared() {
        return OtherPlayers.isShared();
    }

    @Override
    public int countOthers() {
        return OtherPlayers.count();
    }

    @Override
    public boolean isUsedByOthers(String mod) {
        return OtherPlayers.count() > 0 && OtherPlayers.isReachedBy(mod);
    }

    @Override
    public void tellOthers(String line) {
        OtherPlayers.tell(line);
    }

    @Override
    public void offerOthers(List<SharedChange> changes) {
        SharedChanges.send(changes);
    }

    @Override
    public boolean isPlaying() {
        Minecraft client = Minecraft.getInstance();
        return client.level != null && ModViews.openScreen() == null && client.isWindowActive();
    }

    @Override
    public void showScreen(@Nullable Object screen) {
        ModViews.show((Screen) screen);
    }

    @Override
    public boolean isHotwireShown() {
        return ModViews.isHotwireShown();
    }

    @Override
    public boolean isServerSaving() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();

        return server != null ? server.isCurrentlySaving() : HotwireClient.isServerEnding();
    }

    @Override
    public @Nullable Object findWorldServer() {
        return Minecraft.getInstance().getSingleplayerServer();
    }

    @Override
    public void openLink(String link) {
        WebLinks.open(link);
    }

    @Override
    public List<Object> findLongLived() {
        return GameClasses.findLongLived();
    }

    @Override
    public Set<String> getStartupMethods(String className) {
        return GameClasses.getStartupMethods(className);
    }

    @Override
    public Set<String> getJoinMethods(String className) {
        return GameClasses.getJoinMethods(className);
    }

    @Override
    public Set<String> getLoadFinishedMethods(String className) {
        return GameClasses.getLoadFinishedMethods(className);
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public boolean isOfClosedWorld(Object made) {
        if (GameClasses.isServer(made.getClass())) {
            return ((MinecraftServer) made).isStopped();
        }
        return switch (made) {
            case ServerLevel level -> level.getServer().isStopped();
            case ClientLevel level -> level != Minecraft.getInstance().level;
            case Entity entity -> entity.level() != null && this.isOfClosedWorld(entity.level());
            default -> false;
        };
    }

    @Override
    public boolean isReloadMaking() {
        return (GameParts.getBackgroundReload().mayMakeHere() || ModViews.findLoadingOverlay() != null)
                && STACK.walk(frames -> frames.anyMatch(frame -> frame.getClassName().startsWith(RELOAD_TASKS)));
    }

    @Override
    public List<String> findHealthProblems() {
        return GameHealth.findProblems();
    }
}
