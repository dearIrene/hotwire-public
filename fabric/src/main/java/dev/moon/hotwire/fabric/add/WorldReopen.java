package dev.moon.hotwire.fabric.add;

import dev.moon.hotwire.add.ModAdder;
import dev.moon.hotwire.add.TickEnd;
import dev.moon.hotwire.add.WorldBackups;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.ModViews;
import dev.moon.hotwire.fabric.OngoingReload;
import dev.moon.hotwire.fabric.OtherPlayers;
import dev.moon.hotwire.fabric.ResourceReload;
import dev.moon.hotwire.fabric.WorldLossWarning;
import dev.moon.hotwire.fabric.mixin.core.client.gui.screens.DatapackLoadFailureScreenAccessor;
import dev.moon.hotwire.fabric.mixin.core.client.gui.screens.DisconnectedScreenAccessor;
import dev.moon.hotwire.fabric.mixin.core.server.MinecraftServerStorageAccessor;
import dev.moon.hotwire.fabric.mixin.core.util.thread.BlockableEventLoopAccessor;
import dev.moon.hotwire.fabric.mixin.core.world.level.storage.LevelStorageAccessAccessor;
import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.registration.NetworkHandlers;
import dev.moon.hotwire.fabric.version.Spellings;
import dev.moon.hotwire.jvm.JarChannels;
import dev.moon.hotwire.report.LoggedThrows;
import dev.moon.hotwire.telemetry.Telemetry;
import dev.moon.hotwire.ui.Lang;
import dev.moon.hotwire.ui.notices.Notices;
import io.netty.channel.Channel;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.DatapackLoadFailureScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.DirectoryLock;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WorldReopen {
    private static final Logger LOGGER = LoggerFactory.getLogger(WorldReopen.class);
    private static final Duration WAIT = Duration.ofMinutes(2);

    private static final Duration SLOW = Duration.ofSeconds(30);

    private static final Duration SHUTDOWN_WAIT = Duration.ofMinutes(10);

    private static final Duration GIVEN_UP = Duration.ofSeconds(10);
    private static final Duration RELEASED_GRACE = Duration.ofSeconds(2);
    private static final long MB = 1024 * 1024;

    private static final int BACKUP_TRIES = 2;

    private static final int LOCKED_TRIES = 10;
    private static final long BACKUP_PAUSE_MILLIS = 1000;

    private record QueueAtLeave(Queue<Runnable> queue, Set<Runnable> earlier) {
    }

    private static volatile @Nullable QueueAtLeave queueAtLeave;

    public static boolean isLeaving() {
        return queueAtLeave != null;
    }

    private static volatile @Nullable String halfStarted;

    private static volatile @Nullable Screen waitingMenu;

    private WorldReopen() {
    }

    private static volatile boolean closed;

    public static boolean isClosed() {
        return closed;
    }

    private static void tellClosed(boolean now) {
        closed = now;
        closedFor.accept(now);
        if (!now) {
            GameParts.getReloadFailures().runLeftToWorld();
        }
    }

    private static volatile Consumer<Boolean> closedFor = closed -> { };

    public static void tellClosedTo(Consumer<Boolean> listener) {
        closedFor = listener;
    }

    public static Optional<String> findRefusal() {
        if (findOwnServer() == null) {
            return Optional.of(Lang.get("hotwire.reopen.single_player_only"));
        }
        return Optional.empty();
    }

    public static boolean isLeftOnly() {
        Minecraft client = Minecraft.getInstance();
        return (client.level != null || client.getSingleplayerServer() != null) && findOwnServer() == null;
    }

    private static @Nullable IntegratedServer findOwnServer() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        return server != null && server.getClass() == IntegratedServer.class ? server : null;
    }

    private static volatile boolean backupWanted = true;

    public static void setBackupWanted(boolean backup) {
        backupWanted = backup;
    }

    private static Optional<String> findNoRoom(Minecraft client, String level, boolean byPlayer) {
        LevelStorageSource saves = client.getLevelSource();
        try {
            long needed = WorldBackups.findRoomNeeded(WorldBackups.findSize(saves.getBaseDir().resolve(level)));
            long free = WorldBackups.findFreeSpace(saves.getBackupPath());
            if (free >= needed) {
                return Optional.empty();
            }

            long neededMb = Math.ceilDiv(needed, MB);
            long freeMb = free / MB;

            LOGGER.info("[Hotwire] the world {} needs {} MB for its backup and the disk has {} MB free, so it is not"
                    + " backed up", level, neededMb, freeMb);
            String key = byPlayer ? "hotwire.reopen.backup_no_room" : "hotwire.reopen.backup_skipped_no_room";
            return Optional.of(Lang.get(key, level, neededMb, freeMb));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Hotwire] the room for the world {}'s backup could not be measured: {}", level, e.toString());
            return Optional.empty();
        }
    }

    private static Optional<String> findRoomRefusal(Minecraft client, String level, boolean backup,
            boolean byPlayer) {
        if (!backup || !byPlayer) {
            return Optional.empty();
        }
        return findNoRoom(client, level, true);
    }

    private static void backUpIfAsked(Minecraft client, String level, boolean backup, boolean byPlayer)
            throws InterruptedException {
        if (!backup) {
            return;
        }
        Optional<String> noRoom = findNoRoom(client, level, byPlayer);
        if (noRoom.isPresent()) {
            Notices.show("Hotwire", noRoom.get());
            if (byPlayer) {
                openOrSay(client, level);
                throw new IllegalStateException(noRoom.get());
            }
            return;
        }
        Path backups = client.getLevelSource().getBackupPath();
        long size;

        boolean interrupted = Thread.interrupted();
        boolean filled = false;
        try {
            Set<Path> before = WorldBackups.list(backups);
            try {
                for (int tried = 1; ; tried++) {
                    boolean opening = true;
                    try (LevelStorageSource.LevelStorageAccess access = client.getLevelSource().createAccess(level)) {
                        opening = false;
                        size = access.makeWorldBackup();
                        break;
                    } catch (IOException | RuntimeException e) {
                        filled = WorldBackups.isFull(backups);
                        deleteFailedBackup(backups, before, level);

                        boolean locked = e instanceof OverlappingFileLockException
                                || (opening && e instanceof IOException);
                        if (filled || tried >= (locked ? LOCKED_TRIES : BACKUP_TRIES)
                                || !(e instanceof IOException || locked)) {
                            throw e;
                        }
                        LOGGER.info("[Hotwire] the backup of {} {}; it is made again in a second", level, locked
                                ? "found the world's folder locked" : "could not read " + WorldBackups.findUnread(level, e));
                        Thread.sleep(BACKUP_PAUSE_MILLIS);
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        } catch (IOException | RuntimeException e) {
            Runnable tell = () -> LOGGER.warn("[Hotwire] the world {} could not be backed up at {}", level,
                    new Telemetry.Plain(WorldBackups.findUnread(level, e)), e);
            if (filled) {
                Telemetry.runUnsent(tell);
            } else {
                tell.run();
            }
            if (!byPlayer) {
                Notices.show("Hotwire", Lang.get("hotwire.reopen.backup_skipped_failed", level, e.getMessage()));
                return;
            }
            Notices.show("Hotwire", Lang.get("hotwire.reopen.backup_failed", e.getMessage()));
            openOrSay(client, level);
            String failed = Lang.get("hotwire.reopen.backup_failed", e.getMessage());
            throw filled ? new DiskFull(failed, e) : new IllegalStateException(failed, e);
        }
        LOGGER.info("[Hotwire] the world {} was backed up, {} MB", level, size / MB);
        Notices.show("Hotwire", Lang.get("hotwire.reopen.backed_up", level));
    }

    private static void deleteFailedBackup(Path backups, Set<Path> before, String level) {
        try {
            for (Path gone : WorldBackups.deleteNewZips(backups, before, level)) {
                LOGGER.info("[Hotwire] deleted the failed backup {}", gone);
            }
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] the failed backup in {} could not be deleted", backups, e);
        }
    }

    public static ModAdder.Result add(Supplier<ModAdder.Result> add, boolean byPlayer,
            BiFunction<ModAdder.Result.Added, String, ModAdder.Result> takeBack) {
        if (isLeftOnly()) {
            try {
                return runAround(add, byPlayer);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new ModAdder.Result.Refused("the add was interrupted while the server was being left");
            }
        }
        Optional<String> cannot = findRefusal();
        if (cannot.isPresent()) {
            return new ModAdder.Result.Refused(cannot.get());
        }
        Minecraft client = Minecraft.getInstance();
        boolean backup = backupWanted;
        try {
            String level = getFolderOf(Objects.requireNonNull(client.getSingleplayerServer()));
            Optional<String> noRoom = findRoomRefusal(client, level, backup, byPlayer);
            if (noRoom.isPresent()) {
                Notices.show("Hotwire", noRoom.get());
                return new ModAdder.Result.Refused(noRoom.get());
            }
            leave(client);
            tellClosed(true);
            try {
                backUpIfAsked(client, level, backup, byPlayer);
                ModAdder.Result result = add.get();
                if (result instanceof ModAdder.Result.Failed failed && failed.leftBehind()) {
                    return new ModAdder.Result.Failed(failed.reason() + " " + Lang.get("hotwire.reopen.stays_closed"),
                            failed.cause(), true);
                }
                if (!(result instanceof ModAdder.Result.Added added)) {
                    openOrSay(client, level);
                    return result;
                }
                try {
                    WorldLossWarning.allowOnce(level);
                    open(client, level);
                    return result;
                } catch (WorldRefusal e) {
                    LOGGER.warn("[Hotwire] the world {} would not open with {}: {}", level, added.ids(),
                            e.getMessage(), e.getCause());
                    ModAdder.Result back = takeBack.apply(added, e.getMessage());
                    openOrSay(client, level);

                    showStopped(added.name(), ModAdder.isRestartOnly(back));
                    return back;
                } catch (IllegalStateException e) {
                    tellNotReopened(level, e);
                    Notices.show("Hotwire", Lang.get("hotwire.reopen.not_reopened", e.getMessage()));
                    WorldBackups.noteNotReopened(String.valueOf(e.getMessage()));
                    return result;
                }
            } finally {
                tellClosed(false);
                showWaitingMenu(client);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ModAdder.Result.Refused("the add was interrupted while the world was closing or opening");
        } catch (IllegalStateException e) {
            Runnable tell = () -> LOGGER.warn("[Hotwire] Save and add could not finish", e);
            if (e instanceof DiskFull) {
                Telemetry.runUnsent(tell);
            } else {
                tell.run();
            }
            return new ModAdder.Result.Failed(Lang.get("hotwire.reopen.add_failed", e.getMessage()), e);
        }
    }

    public static <T> T runAround(Supplier<T> add, boolean byPlayer) throws InterruptedException {
        return runAround(add, byPlayer, result -> false);
    }

    public static <T> T runAround(Supplier<T> add, boolean byPlayer, Predicate<T> staysClosed)
            throws InterruptedException {
        Minecraft client = Minecraft.getInstance();
        if (isLeftOnly()) {
            leave(client);
            try {
                return add.get();
            } finally {
                showWaitingMenu(client);
            }
        }
        IntegratedServer server = client.getSingleplayerServer();
        if (server == null) {
            throw new IllegalStateException("no single-player world is open");
        }
        String level = getFolderOf(server);
        boolean backup = backupWanted;
        Optional<String> noRoom = findRoomRefusal(client, level, backup, byPlayer);
        if (noRoom.isPresent()) {
            Notices.show("Hotwire", noRoom.get());
            throw new IllegalStateException(noRoom.get());
        }
        leave(client);
        tellClosed(true);
        try {
            backUpIfAsked(client, level, backup, byPlayer);
            T result;
            try {
                result = add.get();
            } catch (RuntimeException e) {
                openOrSay(client, level);
                throw e;
            }
            if (staysClosed.test(result)) {
                LOGGER.info("[Hotwire] the world {} stays closed after the switch", level);
            } else {
                openOrSay(client, level);
            }
            return result;
        } finally {
            tellClosed(false);
            showWaitingMenu(client);
        }
    }

    private static void showWaitingMenu(Minecraft client) {
        Screen waiting = waitingMenu;
        waitingMenu = null;
        if (waiting != null) {
            client.execute(() -> {
                if (client.level == null && ModViews.openScreen() instanceof GenericMessageScreen) {
                    ModViews.show(waiting);
                }
            });
        }
    }

    public static void showStopped(String name) {
        showStopped(name, false);
    }

    private static void showStopped(String name, boolean atStart) {
        Minecraft client = Minecraft.getInstance();
        String title = Lang.get(atStart ? "hotwire.reopen.needs_start.title" : "hotwire.reopen.refused_add.title",
                name);
        String said = Lang.get(atStart ? "hotwire.reopen.needs_start" : "hotwire.reopen.refused_add", name);
        client.execute(() -> {
            Screen under = ModViews.openScreen();
            ModViews.show(new AlertScreen(() -> ModViews.show(under), Component.literal(title),
                    Component.literal(said)));
        });
    }

    public static synchronized void refuseWorldsFor(String name) {
        String before = halfStarted;
        halfStarted = before == null ? name : before + ", " + name;
    }

    public static boolean refuseOpen(Runnable onFail) {
        String half = halfStarted;
        if (half == null) {
            return false;
        }

        LOGGER.info("[Hotwire] a world was not opened: {} stays half started until the game restarts", half);
        onFail.run();
        Screen back = ModViews.openScreen();
        Component title = Component.literal(Lang.get("hotwire.reopen.half_started.title"));
        Component text = Component.literal(Lang.get("hotwire.reopen.half_started", half));
        ModViews.show(new AlertScreen(() -> ModViews.show(back), title, text));
        return true;
    }

    private static void openOrSay(Minecraft client, String level) throws InterruptedException {
        try {
            WorldLossWarning.allowOnce(level);
            open(client, level);
        } catch (IllegalStateException e) {
            tellNotReopened(level, e);
            Notices.show("Hotwire", Lang.get("hotwire.reopen.not_reopened", e.getMessage()));
            WorldBackups.noteNotReopened(String.valueOf(e.getMessage()));
        }
    }

    private static String getFolderOf(IntegratedServer server) {
        Path root = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        return String.valueOf(root.getFileName());
    }

    public static void leave(Minecraft client) throws InterruptedException {
        JarChannels.makeUninterruptible();
        IntegratedServer leaving = client.getSingleplayerServer();
        if (leaving != null && OtherPlayers.count() > 0) {
            OtherPlayers.sendAway(leaving, Lang.get("hotwire.shared.others_closed"));
        }
        ClientPacketListener listener = client.getConnection();
        Channel channel = listener == null ? null
                : NetworkHandlers.findChannel(listener.getConnection());
        TickEnd.run(() -> {
            Queue<Runnable> queue = ((BlockableEventLoopAccessor) client).hotwire$getPending();
            Set<Runnable> earlier = Collections.newSetFromMap(new IdentityHashMap<>());
            earlier.addAll(queue);
            queueAtLeave = new QueueAtLeave(queue, earlier);

            ResourceReload.layOutChat();

            try {
                Spellings.leaveWorld(client);
                waitingMenu = ModViews.openScreen();
                ModViews.show(new GenericMessageScreen(Component.literal(Lang.get("hotwire.find.switching"))));
            } finally {
                queueAtLeave = null;
            }
        });
        long deadline = System.nanoTime() + WAIT.toNanos();
        long slow = System.nanoTime() + SLOW.toNanos();
        long released = 0;
        boolean asked = false;

        Thread serverThread = leaving == null ? null : leaving.getRunningThread();
        while (client.level != null || client.hasSingleplayerServer()
                || (serverThread != null && serverThread.isAlive())) {
            if (released == 0 && leaving != null && !client.hasSingleplayerServer()) {
                released = System.nanoTime();
            }
            if (!asked && leaving != null && released != 0
                    && System.nanoTime() - released > RELEASED_GRACE.toNanos() && leaving.isRunning()) {
                asked = true;
                leaving.halt(false);
            }
            if (slow != 0 && System.nanoTime() > slow) {
                slow = 0;
                Thread.getAllStackTraces().forEach((thread, stack) -> LOGGER.info("[Hotwire] the close is slow; {} {}"
                        + " at {}", thread.getName(), thread.getState(), Arrays.stream(stack).limit(12)
                        .map(String::valueOf).collect(Collectors.joining(" < "))));
            }
            boolean shuttingDown = client.level == null && !client.hasSingleplayerServer() && leaving != null
                    && !leaving.isRunning();
            if (System.nanoTime() > deadline + (shuttingDown ? SHUTDOWN_WAIT.minus(WAIT).toNanos() : 0)) {
                throw new IllegalStateException("the world or its server did not close in "
                        + (shuttingDown ? SHUTDOWN_WAIT : WAIT).toSeconds() + " s"
                        + (leaving == null ? "" : "; its thread is at " + describeWhere(leaving.getRunningThread())));
            }
            Thread.sleep(200);
        }

        if (leaving != null && serverThread != null && !serverThread.isAlive()) {
            releaseLeftLock(leaving);
        }
        awaitClosed(channel);
    }

    private static void releaseLeftLock(IntegratedServer left) {
        try {
            LevelStorageSource.LevelStorageAccess access = ((MinecraftServerStorageAccessor) left).hotwire$getStorage();
            DirectoryLock lock = ((LevelStorageAccessAccessor) access).hotwire$getLock();
            if (lock != null && lock.isValid()) {
                LOGGER.info("[Hotwire] the left world's server ended its stop with the world's folder locked; Hotwire"
                        + " lets go of it");
                access.safeClose();
            }
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] the left world's lock could not be read: {}", e.toString());
        }
    }

    @SuppressWarnings("ReferenceEquality")
    public static boolean dropEarlierTasks(Queue<?> queue) {
        QueueAtLeave at = queueAtLeave;
        if (at == null || at.queue() != queue) {
            return false;
        }

        queue.removeIf(task -> at.earlier().contains(task)
                && !OngoingReload.isReloadTask(task.getClass().getName()));
        return true;
    }

    private static void awaitClosed(@Nullable Channel channel) throws InterruptedException {
        if (channel == null || channel.eventLoop().inEventLoop()) {
            return;
        }
        try {
            if (channel.closeFuture().await(WAIT.toMillis())) {
                for (int round = 0; round < 2; round++) {
                    channel.eventLoop().submit(() -> { }).get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
                }
            }
        } catch (ExecutionException | TimeoutException | RejectedExecutionException e) {
            LOGGER.warn("[Hotwire] the old connection's last events were not waited for: {}", e.toString());
        }
    }

    private static String describeWhere(Thread thread) {
        StringBuilder out = new StringBuilder(thread.getState().toString());
        StackTraceElement[] stack = thread.getStackTrace();
        for (int at = 0; at < Math.min(14, stack.length); at++) {
            out.append(" < ").append(stack[at]);
        }
        return out.toString();
    }

    public static void open(Minecraft client, String level) throws InterruptedException {
        try (LoggedThrows said = LoggedThrows.listen()) {
            try {
                openAndAwait(client, level, said);
            } catch (IllegalStateException e) {
                Throwable why = said.getLast();
                if (why != null && e.getCause() == null) {
                    e.initCause(why);
                }
                throw e;
            }
        } finally {
            WorldLossWarning.endAllowance(level);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static void openAndAwait(Minecraft client, String level, LoggedThrows said) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();

        while (ModViews.openOverlay() != null || GameParts.getBackgroundReload().isBusy()) {
            if (System.nanoTime() > deadline) {
                if (ModViews.openOverlay() == null) {
                    LOGGER.info("[Hotwire] a reload with the game drawing ran {} s; the world {} opens beside it",
                            WAIT.toSeconds(), level);
                    break;
                }
                throw new IllegalStateException("a reload held the game for " + WAIT.toSeconds() + " s, so the world "
                        + level + " was not opened");
            }
            Thread.sleep(200);
        }

        deadline = System.nanoTime() + WAIT.toNanos();
        if (!awaitUnlocked(client, level, deadline)) {
            LOGGER.info("[Hotwire] the world {} is not opened by Hotwire: the player is in a world already", level);
            return;
        }
        boolean[] refused = new boolean[1];
        boolean[] declined = new boolean[1];
        boolean[] asked = new boolean[1];
        Object before = ModViews.openScreen();

        showWaitingMenu(client);
        client.execute(() -> {
            Screen menu = ModViews.openScreen();
            client.createWorldOpenFlows().openWorld(level, () -> {
                Screen question = ModViews.openScreen();

                declined[0] = question instanceof BackupConfirmScreen || question instanceof ConfirmScreen;
                refused[0] = true;
                ModViews.show(menu instanceof GenericMessageScreen ? null : menu);
            });
            asked[0] = true;
        });
        boolean questioned = false;
        long atTitle = 0;
        long told = System.nanoTime();
        Set<String> screens = new LinkedHashSet<>();
        while (client.player == null || client.level == null) {
            if (System.nanoTime() - told > 10_000_000_000L) {
                told = System.nanoTime();
                Object shown = ModViews.openScreen();
                LOGGER.debug("[Hotwire] the world {} is not open yet; the game shows {}", level,
                        shown == null ? "no screen" : shown.getClass().getName()
                                + (shown instanceof Screen screen ? " \"" + screen.getTitle().getString() + "\"" : ""));
            }
            Screen now = ModViews.openScreen();
            questioned |= now != before && isQuestion(now);
            if (now != null) {
                screens.add(now.getClass().getName());
            }
            if (refused[0]) {
                LOGGER.info("[Hotwire] the game refused the world {} after the screens {}", level, screens);

                if (declined[0] || (questioned && said.getLast() == null)) {
                    throw new Declined("the world " + level + " was left closed at the game's question");
                }
                throw new WorldRefusal("the game would not open the world " + level + " again");
            }
            if (WorldLossWarning.isShown(ModViews.openScreen())) {
                throw new WorldRefusal("the world " + level + " waits for the player: it would open without mods it"
                        + " holds content of");
            }

            if (ModViews.openScreen() instanceof DatapackLoadFailureScreen failed && failed != before) {
                GameHold.onGameAndWait(((DatapackLoadFailureScreenAccessor) failed).hotwire$getCancel());
                throw new WorldRefusal("the data packs of the world " + level + " failed to load");
            }

            if (ModViews.openScreen() instanceof DisconnectedScreen dropped && dropped != before) {
                Component reason = ((DisconnectedScreenAccessor) dropped).hotwire$getDetails().reason();
                String key = reason.getContents() instanceof TranslatableContents words ? words.getKey() : "no key";
                String why = "the join of the world " + level + " was disconnected: " + key + ", "
                        + reason.getString();
                closeAfterDrop(client, dropped);

                if (key.equals("multiplayer.disconnect.slow_login")) {
                    throw new IllegalStateException(why);
                }
                throw new WorldRefusal(why);
            }

            boolean isGivenUp = asked[0] && now instanceof TitleScreen && !client.hasSingleplayerServer();
            atTitle = !isGivenUp ? 0 : atTitle == 0 ? System.nanoTime() : atTitle;
            if (atTitle != 0 && System.nanoTime() - atTitle > GIVEN_UP.toNanos()) {
                throw new IllegalStateException("the game went back to the title in place of opening the world "
                        + level);
            }
            if (System.nanoTime() > deadline) {
                Object shown = ModViews.openScreen();
                String why = "the world " + level + " did not open again in " + WAIT.toSeconds()
                        + " s; the game shows " + (shown == null ? "no screen" : shown.getClass().getName());

                if (isQuestion(ModViews.openScreen())) {
                    throw new WaitsOnPlayer(why);
                }
                throw new IllegalStateException(why);
            }
            Thread.sleep(200);
        }
    }

    private static void closeAfterDrop(Minecraft client, DisconnectedScreen dropped) throws InterruptedException {
        IntegratedServer server = client.getSingleplayerServer();
        if (server == null) {
            return;
        }
        try {
            if (server.isRunning()) {
                server.halt(false);
            }
            leave(client);
        } catch (IllegalStateException e) {
            LOGGER.warn("[Hotwire] the world whose join was dropped did not close", e);
        }
        waitingMenu = dropped;
        showWaitingMenu(client);
    }

    private static boolean isQuestion(@Nullable Screen screen) {
        return screen != null && !(screen instanceof TitleScreen)
                && screen.children().stream().anyMatch(AbstractButton.class::isInstance);
    }

    private static boolean awaitUnlocked(Minecraft client, String level, long deadline) throws InterruptedException {
        Path lock = client.getLevelSource().getBaseDir().resolve(level).resolve("session.lock");
        while (client.level == null && isLocked(lock)) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the world " + level + " was still being saved after "
                        + WAIT.toSeconds() + " s");
            }
            Thread.sleep(200);
        }
        return client.level == null;
    }

    private static boolean isLocked(Path lock) {
        if (!Files.exists(lock)) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            FileLock free = channel.tryLock();
            if (free == null) {
                return true;
            }
            free.release();
            return false;
        } catch (OverlappingFileLockException | IOException e) {
            return true;
        }
    }

    static final class WorldRefusal extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        WorldRefusal(String message) {
            super(message);
        }
    }

    static final class Declined extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        Declined(String message) {
            super(message);
        }
    }

    private static void tellNotReopened(String level, IllegalStateException e) {
        if (e instanceof Declined) {
            LOGGER.info("[Hotwire] {}", e.getMessage());
        } else if (e instanceof WaitsOnPlayer) {
            LOGGER.warn("[Hotwire] the world {} waits on the player: {}", level, e.getMessage());
        } else {
            if (e.getCause() != null) {
                LOGGER.warn("[Hotwire] the world {} did not open again: {}", level, e.getMessage(), e.getCause());
            } else {
                LOGGER.warn("[Hotwire] the world {} did not open again: {}", level, e.getMessage());
            }
        }
    }

    static final class WaitsOnPlayer extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        WaitsOnPlayer(String message) {
            super(message);
        }
    }

    private static final class DiskFull extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        DiskFull(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
