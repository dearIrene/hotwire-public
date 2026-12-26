package dev.moon.hotwire.fabric.registration;

import com.mojang.brigadier.CommandDispatcher;
import dev.moon.hotwire.add.HostLists;
import dev.moon.hotwire.add.StartFaults;
import dev.moon.hotwire.engine.LifecycleListeners;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.ModViews;
import dev.moon.hotwire.fabric.SoundRestart;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.fabric.version.CommandTrees;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.plan.SwitchPlan;
import dev.moon.hotwire.registration.ArchitecturyEventRegistration;
import dev.moon.hotwire.registration.OneConfigEventRecorder;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.Registration;
import dev.moon.hotwire.registration.RegistrationJournal;
import dev.moon.hotwire.registration.StartTellings;
import dev.moon.hotwire.report.ThreadFrames;
import dev.moon.hotwire.switching.ModSwitcher;
import dev.moon.hotwire.telemetry.Telemetry;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ModLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModLifecycle.class);
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final int JOIN_ASKS = 100;
    private static final int JOIN_ASK_MILLIS = 50;

    private final Map<String, CompletableFuture<?>> stuck = new ConcurrentHashMap<>();

    private final Queue<CompletableFuture<?>> stops = new ConcurrentLinkedQueue<>();

    private record LastStop(@Nullable WeakReference<MinecraftServer> server, boolean ofServer, boolean ofPlayers,
            boolean ofClient, @Nullable Set<String> serverParts) {
        @SuppressWarnings("ReferenceEquality")
        boolean isOf(@Nullable MinecraftServer now) {
            return now != null && this.server != null && this.server.get() == now;
        }
    }

    private static final LastStop EVERYTHING = new LastStop(null, true, true, true, null);

    private final Map<String, List<String>> clientStops = new ConcurrentHashMap<>();
    private final Map<String, LastStop> lastStops = new ConcurrentHashMap<>();

    public List<String> stop(String id, RegistrationJournal journal, Minecraft client) {
        this.stopClient(id, journal, client);
        return this.stopServer(id, journal, client);
    }

    void stopClient(String id, RegistrationJournal journal, Minecraft client) {
        if (!LifecycleListeners.isUnstarted(id)
                && listensTo(id, journal, ClientPlayConnectionEvents.DISCONNECT)) {
            List<String> ofClient = new ArrayList<>();
            this.clientStops.put(id, ofClient);
            this.onThread(work -> GameHold.onGameBeforeNextFrame(work, client), () -> {
                ClientPacketListener connection = client.getConnection();
                if (connection != null) {
                    callEach(id, journal, ClientPlayConnectionEvents.DISCONNECT, ofClient, listener ->
                            ((ClientPlayConnectionEvents.Disconnect) listener).onPlayDisconnect(connection, client));
                }
            }, "client", true);
        }
    }

    List<String> stopServer(String id, RegistrationJournal journal, Minecraft client) {
        List<String> told = this.clientStops.remove(id);
        List<String> ofClient = told == null ? new ArrayList<>() : told;
        if (LifecycleListeners.isUnstarted(id)) {
            this.lastStops.remove(id);
            LOGGER.info("[Hotwire] {} never started through; its stop listeners are not run", id);
            return List.of();
        }
        List<String> ofPlayers = new ArrayList<>();
        List<String> ofServer = new ArrayList<>();
        MinecraftServer server = GameClasses.findServer(client);
        Set<String> serverParts = ConcurrentHashMap.newKeySet();
        Predicate<Object> noted = listener -> {
            serverParts.add(findPartOf(id, listener));
            return true;
        };
        if (server != null && !server.isStopped() && listensTo(id, journal, ServerPlayConnectionEvents.DISCONNECT,
                ServerLifecycleEvents.SERVER_STOPPING, ServerLifecycleEvents.SERVER_STOPPED, findLevelEvent(false),
                ArchitecturyEventRegistration.findLifecycleEvent("SERVER_STOPPING"),
                ArchitecturyEventRegistration.findLifecycleEvent("SERVER_STOPPED"))) {
            this.onThread(work -> GameHold.onServer(server, work), () -> {
                for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
                    callEach(id, journal, ServerPlayConnectionEvents.DISCONNECT, ofPlayers, listener ->
                            ((ServerPlayConnectionEvents.Disconnect) listener).onPlayDisconnect(player.connection,
                                    server));
                }
                List<String> threw = new ArrayList<>();
                callEach(id, journal, ServerLifecycleEvents.SERVER_STOPPING, ofServer, threw, listener ->
                        ((ServerLifecycleEvents.ServerStopping) listener).onServerStopping(server), noted);
                callArchitectury(id, journal, "SERVER_STOPPING", ofServer, threw, server);

                for (ServerLevel level : server.getAllLevels()) {
                    callEach(id, journal, findLevelEvent(false), ofServer, threw, listener ->
                            callLevel(listener, server, level, false), noted);
                }

                if (!threw.isEmpty()) {
                    LOGGER.info("[Hotwire] {} is not told the server stopped, as its stop threw: {}", id, threw);
                    return;
                }
                callEach(id, journal, ServerLifecycleEvents.SERVER_STOPPED, ofServer, listener ->
                        ((ServerLifecycleEvents.ServerStopped) listener).onServerStopped(server), noted);
                callArchitectury(id, journal, "SERVER_STOPPED", ofServer, new ArrayList<>(), server);
            }, "server", true);
        }
        this.lastStops.put(id, new LastStop(server == null ? null : new WeakReference<>(server), !ofServer.isEmpty(),
                !ofPlayers.isEmpty(), !ofClient.isEmpty(), Set.copyOf(serverParts)));
        List<String> ran = new ArrayList<>(ofPlayers);
        ran.addAll(ofServer);
        ran.addAll(ofClient);
        return ran;
    }

    public List<String> start(String id, RegistrationJournal journal, Minecraft client) {
        return this.start(id, journal, client, new ArrayList<>(), false);
    }

    private List<String> start(String id, RegistrationJournal journal, Minecraft client, List<String> threw,
            boolean stayed) {
        List<String> ran = new ArrayList<>();
        MinecraftServer server = GameClasses.findServer(client);
        LastStop before = this.lastStops.remove(id);
        List<String> told = this.clientStops.remove(id);
        LastStop last = before != null && (stayed || before.isOf(server)) ? before
                : stayed ? new LastStop(null, false, false, told != null, Set.of()) : EVERYTHING;

        if (server != null ? server.isRunning() : client.level != null) {
            HostLists.openServerConfigs(server);
        }

        if (server != null && server.isRunning() && listensTo(id, journal, ServerLifecycleEvents.SERVER_STARTING,
                ServerLifecycleEvents.SERVER_STARTED, ServerPlayConnectionEvents.JOIN, findLevelEvent(true),
                ArchitecturyEventRegistration.findLifecycleEvent("SERVER_STARTING"),
                ArchitecturyEventRegistration.findLifecycleEvent("SERVER_STARTED"))) {
            Set<String> parts = last.serverParts();
            Predicate<Object> stopped = parts == null ? listener -> true
                    : listener -> parts.contains(findPartOf(id, listener));
            this.onThread(work -> GameHold.onServer(server, work), () -> {
                if (last.ofServer()) {
                    callEach(id, journal, ServerLifecycleEvents.SERVER_STARTING, ran, threw, listener ->
                            ((ServerLifecycleEvents.ServerStarting) listener).onServerStarting(server), stopped);
                    callArchitectury(id, journal, "SERVER_STARTING", ran, threw, server);

                    for (ServerLevel level : server.getAllLevels()) {
                        callEach(id, journal, findLevelEvent(true), ran, threw, listener ->
                                callLevel(listener, server, level, true), stopped);
                    }
                    callEach(id, journal, ServerLifecycleEvents.SERVER_STARTED, ran, threw, listener ->
                            ((ServerLifecycleEvents.ServerStarted) listener).onServerStarted(server), stopped);
                    callArchitectury(id, journal, "SERVER_STARTED", ran, threw, server);
                }
                for (ServerPlayer player : last.ofPlayers() ? List.copyOf(server.getPlayerList().getPlayers())
                        : List.<ServerPlayer>of()) {
                    boolean known = client.player == null || !client.player.getUUID().equals(player.getUUID())
                            || isTold(player);

                    List<String> joined = known ? ran : new ArrayList<>();
                    List<String> failed = known ? threw : new ArrayList<>();
                    Runnable join = () -> callEach(id, journal, ServerPlayConnectionEvents.JOIN, joined, failed,
                            listener -> ((ServerPlayConnectionEvents.Join) listener).onPlayReady(player.connection,
                                    ServerPlayNetworking.getSender(player), server), listener -> true);
                    if (known) {
                        join.run();
                    } else {
                        joinOnceTold(server, player, join, JOIN_ASKS);
                    }
                }
            }, "server", false);
        }

        if (!last.ofClient() || !listensTo(id, journal, ClientPlayConnectionEvents.JOIN,
                ClientCommandRegistrationCallback.EVENT)) {
            return ran;
        }
        this.onThread(work -> GameHold.onGameBeforeNextFrame(work, client), () -> {
            ClientPacketListener connection = client.getConnection();
            if (connection == null) {
                return;
            }
            CommandDispatcher<FabricClientCommandSource> commands = CommandRegistration.findClientDispatcher();
            if (commands != null) {
                CommandBuildContext context = CommandTrees.makeBuildContext(connection);
                int already = ran.size();
                callEach(id, journal, ClientCommandRegistrationCallback.EVENT, ran, threw, listener ->
                        ((ClientCommandRegistrationCallback) listener).register(commands, context), listener -> true);
                if (ran.size() > already) {
                    GameParts.getCommands().resendCommands(true);
                }
            }
            callEach(id, journal, ClientPlayConnectionEvents.JOIN, ran, threw, listener ->
                    ((ClientPlayConnectionEvents.Join) listener).onPlayReady(connection,
                            ClientPlayNetworking.getSender(), client), listener -> true);
        }, "client", false);
        return ran;
    }

    private static void joinOnceTold(MinecraftServer server, ServerPlayer player, Runnable join, int asksLeft) {
        if (asksLeft == 0 || isTold(player)) {
            LOGGER.debug("[Hotwire] the join listeners run after {} asks", JOIN_ASKS - asksLeft);
            join.run();
        } else {
            CompletableFuture.delayedExecutor(JOIN_ASK_MILLIS, TimeUnit.MILLISECONDS).execute(() ->
                    server.execute(() -> {
                        if (!player.hasDisconnected()) {
                            joinOnceTold(server, player, join, asksLeft - 1);
                        }
                    }));
        }
    }

    private static boolean isTold(ServerPlayer player) {
        return ServerPlayNetworking.getSendable(player).containsAll(ClientPlayNetworking.getGlobalReceivers());
    }

    public List<String> startAdded(String id, RegistrationJournal journal, Minecraft client) {
        List<String> threw = new ArrayList<>();
        List<String> ran = this.start(id, journal, client, threw, false);
        if (!threw.isEmpty()) {
            throw new IllegalStateException("its start listeners threw: " + String.join(", ", threw));
        }
        return ran;
    }

    private static Object findLevelEvent(boolean load) {
        return Spellings.getLevelEvent(load);
    }

    private static void callLevel(Object listener, MinecraftServer server, ServerLevel level, boolean load) {
        Spellings.runLevelListener(listener, server, level, load);
    }

    private static boolean listensTo(String id, RegistrationJournal journal, @Nullable Object... events) {
        return journal.getLive(id).stream().anyMatch(entry -> Arrays.stream(events).filter(Objects::nonNull).anyMatch(
                event -> entry.registration() instanceof EventRegistration fabric
                        ? fabric.listensTo(event)
                        : entry.registration() instanceof ArchitecturyEventRegistration architectury
                                && architectury.listensTo(event)));
    }

    private static void callEach(String id, RegistrationJournal journal, Object event, List<String> ran,
            Consumer<Object> call) {
        callEach(id, journal, event, ran, call, listener -> true);
    }

    private static void callEach(String id, RegistrationJournal journal, Object event, List<String> ran,
            Consumer<Object> call, Predicate<Object> runs) {
        callEach(id, journal, event, ran, new ArrayList<>(), call, runs);
    }

    private static void callEach(String id, RegistrationJournal journal, Object event, List<String> ran,
            List<String> threw, Consumer<Object> call, Predicate<Object> runs) {
        for (RegistrationJournal.Entry entry : journal.getLive(id)) {
            if (!(entry.registration() instanceof EventRegistration registration) || !registration.listensTo(event)) {
                continue;
            }
            Object listener = registration.findListener();
            if (listener == null || !runs.test(listener)) {
                continue;
            }
            try {
                call.accept(listener);
                ran.add(registration.describe());
            } catch (RuntimeException | LinkageError e) {
                Runnable tell = () -> LOGGER.warn("[Hotwire] {}'s listener {} threw while the mod was stopped or"
                        + " started", id, registration.describe(), e);
                if (StartFaults.isFailingAtLaunchToo(e, ModLifecycle.class.getClassLoader())) {
                    Telemetry.runUnsent(tell);
                } else {
                    tell.run();
                }
                threw.add(registration.describe());
            }
        }
    }

    private static String findPartOf(String id, Object listener) {
        Class<?> type = listener.getClass();
        int lambda = type.isHidden() ? type.getName().indexOf("$$Lambda") : -1;
        if (lambda >= 0) {
            try {
                type = Class.forName(type.getName().substring(0, lambda), false, type.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                return id;
            }
        }
        String nested = Owners.findNestedModOf(type);
        return nested != null ? nested : id;
    }

    private static void callArchitectury(String id, RegistrationJournal journal, String name, List<String> ran,
            List<String> threw, Object... arguments) {
        Object event = ArchitecturyEventRegistration.findLifecycleEvent(name);
        if (event == null) {
            return;
        }
        for (RegistrationJournal.Entry entry : journal.getLive(id)) {
            if (entry.registration() instanceof ArchitecturyEventRegistration registration
                    && registration.listensTo(event)) {
                try {
                    registration.call(arguments);
                    ran.add("Architectury's " + name);
                } catch (RuntimeException | LinkageError e) {
                    LOGGER.warn("[Hotwire] {}'s listener on Architectury's {} threw as the mod stopped or started", id,
                            name, e);
                    threw.add("Architectury's " + name);
                }
            }
        }
    }

    public static void onGameStopping(Set<String> off, RegistrationJournal journal, Minecraft client) {
        for (String id : off) {
            List<String> ran = onGameStopping(id, journal, client);
            if (!ran.isEmpty()) {
                LOGGER.info("[Hotwire] {}, off, stopped with the game: {}", id, ran);
            }
        }
    }

    private static List<String> onGameStopping(String id, RegistrationJournal journal, Minecraft client) {
        List<String> ran = new ArrayList<>();
        for (RegistrationJournal.Entry entry : journal.getEntries(id)) {
            if (entry.registration() instanceof EventRegistration registration
                    && registration.listensTo(ClientLifecycleEvents.CLIENT_STOPPING)
                    && !journal.isLive(entry.sequence())
                    && registration.findListener() instanceof ClientLifecycleEvents.ClientStopping listener) {
                try {
                    listener.onClientStopping(client);
                    ran.add(registration.describe());
                } catch (RuntimeException | LinkageError e) {
                    LOGGER.warn("[Hotwire] {}'s listener {} threw as the game closed", new Telemetry.Plain(id),
                            registration.describe(), e);
                }
            }
        }
        return ran;
    }

    public List<String> runSetup(String id, RegistrationJournal journal, Minecraft client) {
        List<String> ran = new ArrayList<>();
        this.onThread(work -> GameHold.onGameBeforeNextFrame(work, client), () -> {
            callEach(id, journal, ClientLifecycleEvents.CLIENT_STARTED, ran, listener ->
                    ((ClientLifecycleEvents.ClientStarted) listener).onClientStarted(client));
            callArchitectury(id, journal, "SETUP", ran, new ArrayList<>());
            callOneConfigInitialization(id, journal, ran);
        }, "client", false);
        return ran;
    }

    private volatile Supplier<byte @Nullable []> game = () -> null;

    public void readGameWith(Supplier<byte @Nullable []> bytes) {
        this.game = bytes;
    }

    public List<String> tellStart(String id, RegistrationJournal journal, Minecraft client) {
        List<String> ran = new ArrayList<>();
        List<StartTellings.Telling> tellings = this.findTellings(id, journal);
        if (!tellings.isEmpty()) {
            this.onThread(work -> GameHold.onGameBeforeNextFrame(work, client), () -> tellings.forEach(one ->
                    callEach(id, journal, one.event(), ran, one.tell())), "client", false);
        }
        return ran;
    }

    private List<StartTellings.Telling> findTellings(String id, RegistrationJournal journal) {
        boolean listens = journal.getLive(id).stream()
                .anyMatch(entry -> entry.registration() instanceof EventRegistration);
        byte[] mixed = listens ? this.game.get() : null;
        return mixed == null ? List.of() : StartTellings.find(mixed, Type.getDescriptor(Event.class), "invoker",
                ModLifecycle.class.getClassLoader());
    }

    private static void callOneConfigInitialization(String id, RegistrationJournal journal, List<String> ran) {
        List<Registration> live = journal.getLive(id).stream().map(RegistrationJournal.Entry::registration).toList();
        for (Registration handler : OneConfigEventRecorder.findOnInitialization(live, (one, e) -> LOGGER.warn(
                "[Hotwire] {}'s handler {} on OneConfig's bus threw as it was asked its event", id, one.describe(),
                e))) {
            try {
                OneConfigEventRecorder.runInitialization(handler);
                ran.add("OneConfig's InitializationEvent");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] {}'s handler on OneConfig's InitializationEvent threw as the mod started", id,
                        e);
            }
        }
    }

    private void onThread(Function<Runnable, CompletableFuture<?>> submit, Runnable work, String thread,
            boolean stop) {
        boolean paused = thread.equals("server") && GameHold.isServerPaused();

        CompletableFuture<?> handed = paused ? GameHold.runModsOwnOnPausedServer(work) : null;
        CompletableFuture<?> running = handed != null ? handed : submit.apply(work);
        if (stop) {
            this.stops.add(running);
        }
        CompletableFuture<?> waiting = this.stuck.get(thread);
        if (waiting != null && !waiting.isDone()) {
            return;
        }
        this.stuck.remove(thread);
        try {
            GameHold.await(running, WAIT.toSeconds(), thread.equals("server") ? "Server thread" : "Render thread",
                    "a mod's lifecycle listeners");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            LOGGER.warn("[Hotwire] the mod's lifecycle listeners failed on the {} thread", thread, e.getCause());
        } catch (TimeoutException e) {
            this.stuck.put(thread, running);

            LOGGER.info("[Hotwire] the mod's lifecycle listeners did not finish on the {} thread in {} s; the rest"
                    + " run there without waiting until it answers", thread, WAIT.toSeconds(), findFrames(thread));
        }
    }

    private static @Nullable ThreadFrames findFrames(String thread) {
        String name = thread.equals("server") ? "Server thread" : "Render thread";

        Thread found = ThreadFrames.findThread(name);
        return found == null ? null : ThreadFrames.chain(List.<StackTraceElement[]>of(found.getStackTrace()));
    }

    public ModSwitcher.Lifecycle makeLifecycle(RegistrationJournal journal,
            Minecraft client) {
        return new ModSwitcher.Lifecycle() {
            @Override
            public void onStopping(String id) {
                ModLifecycle.this.stopClient(id, journal, client);
            }

            @Override
            public void onServerStopping(String id) {
                List<String> ran = ModLifecycle.this.stopServer(id, journal, client);
                if (!ran.isEmpty()) {
                    LOGGER.info("[Hotwire] {} stopped through its own listeners: {}", id, ran);
                }
            }

            @Override
            public void onStarted(String id) {
                List<String> ran = ModLifecycle.this.start(id, journal, client);
                if (!ran.isEmpty()) {
                    LOGGER.info("[Hotwire] {} started through its own listeners: {}", id, ran);
                }
            }

            @Override
            public void onStayed(String id) {
                List<String> ran = ModLifecycle.this.start(id, journal, client, new ArrayList<>(), true);
                LOGGER.info("[Hotwire] {} stays on; started again through its own listeners: {}", id, ran);
            }

            @Override
            public CompletableFuture<?> whenStopped() {
                List<CompletableFuture<?>> ran = new ArrayList<>();
                for (CompletableFuture<?> one = ModLifecycle.this.stops.poll(); one != null;
                        one = ModLifecycle.this.stops.poll()) {
                    ran.add(one);
                }
                return CompletableFuture.allOf(ran.toArray(CompletableFuture[]::new));
            }

            @Override
            public void tellBackOn(List<String> order) {
                LifecycleListeners.finishOnNow(order);

                Set<String> starting = LifecycleListeners.findStarting();
                SoundRestart.restartIfChangedBy(order.stream().filter(id -> !starting.contains(id)).toList());
            }

            @Override
            public void prepareSwitch(SwitchPlan plan) {
                LifecycleListeners.begin();
                if (plan.direction() == SwitchPlan.Direction.OFF) {
                    LifecycleListeners.prepareOff(plan.order());
                }
            }

            @Override
            public void finishSwitch(SwitchPlan plan, boolean done, Predicate<String> isOn) {
                if (done && plan.direction() == SwitchPlan.Direction.ON) {
                    LifecycleListeners.markOn(plan.order());
                    HostLists.listMissing(plan.order(), Minecraft.getInstance());
                }
                if (done && plan.direction() == SwitchPlan.Direction.OFF) {
                    LifecycleListeners.finishOff(plan.order().stream().filter(id -> !isOn.test(id)).toList());
                    HostLists.dropHidden(ModViews::openScreen, Minecraft.getInstance());
                }
                LifecycleListeners.end(isOn);
            }
        };
    }
}
