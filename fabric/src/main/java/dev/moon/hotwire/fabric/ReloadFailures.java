package dev.moon.hotwire.fabric;

import com.google.common.collect.MapMaker;
import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.fabric.add.WorldReopen;
import dev.moon.hotwire.fabric.registration.ReloadedLists;
import dev.moon.hotwire.fabric.version.ReloadBands;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.util.Unit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ReloadFailures {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReloadFailures.class);
    private static final long RETRY_GAP_NANOS = 10_000_000_000L;
    private volatile long retriedForWaitAt = -RETRY_GAP_NANOS;

    private final Set<ReloadInstance> ranAgain = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());

    private volatile WeakReference<LoadingOverlay> lastMade = new WeakReference<>(null);

    private volatile @Nullable Throwable lastFailure;

    private volatile boolean leftToWorld;

    public void onOverlayMade(LoadingOverlay overlay) {
        this.lastMade = new WeakReference<>(overlay);
    }

    void forgetFailure() {
        this.lastFailure = null;
    }

    @Nullable Throwable findLastFailure() {
        LoadingOverlay last = this.lastMade.get();
        ReloadInstance reload = last == null ? null : GameParts.getOngoingReload().findReloadOf(last);
        Throwable failure = reload == null ? null : findFailure(reload);
        return failure != null ? failure : this.lastFailure;
    }

    private @Nullable LoadingOverlay findFailedOverlay() {
        LoadingOverlay shown = ModViews.findLoadingOverlay();
        return shown != null ? shown : this.lastMade.get();
    }

    public boolean runAgainOnFailure() {
        if (WorldReopen.isClosed()) {
            this.leftToWorld = true;
            LOGGER.info("[Hotwire] a resource reload failed while the world was closed for a mod change; it runs again"
                    + " once the world is open");
            return true;
        }

        long now = System.nanoTime();
        if (ResourceReload.isAwaitingAssets() && now - this.retriedForWaitAt > RETRY_GAP_NANOS) {
            this.retriedForWaitAt = now;
            LOGGER.info("[Hotwire] a resource reload failed while a mod's state is still coming; it runs again");
            Minecraft game = Minecraft.getInstance();
            ModViews.runSoon(() -> ResourceReload.startAgain(game));
            return true;
        }
        LoadingOverlay failed = this.findFailedOverlay();
        ReloadInstance reload = failed == null ? null : GameParts.getOngoingReload().findReloadOf(failed);
        this.lastFailure = reload == null ? null : findFailure(reload);
        Set<String> off = LoaderModList.getHidden();
        String reason = this.findWhyLeftToGame(failed, reload, off);
        if (reason != null || failed == null || reload == null) {
            LOGGER.info("[Hotwire] a resource reload failed; the game answers it, as {}", reason);
            return false;
        }
        Throwable cause = Objects.requireNonNull(findFailure(reload));
        if (!ReloadedLists.takeOutUnmade(off)) {
            LOGGER.info("[Hotwire] the failed reload ran with {} off", off);
            PackChoices.tellFailed(cause, () -> LOGGER.warn("[Hotwire] a resource reload failed with mods off, on"
                    + " nothing Hotwire could take out; the game answers it", cause));
            return false;
        }
        LOGGER.warn("[Hotwire] a resource reload failed with {} off; what the resources could not make is out, and"
                + " the reload runs again", off, cause);
        return this.runAgain(Minecraft.getInstance(), failed, off) != null;
    }

    public void runLeftToWorld() {
        if (this.leftToWorld) {
            this.leftToWorld = false;
            Minecraft game = Minecraft.getInstance();
            ModViews.runSoon(() -> ResourceReload.startAgain(game));
        }
    }

    private @Nullable String findWhyLeftToGame(@Nullable LoadingOverlay failed, @Nullable ReloadInstance reload,
            Set<String> off) {
        if (failed == null) {
            return "no loading overlay holds it";
        }
        if (reload == null || findFailure(reload) == null) {
            return "its overlay names no failed reload";
        }
        if (off.isEmpty()) {
            return "no mod is off";
        }
        return this.ranAgain.contains(reload) ? "it is one Hotwire ran again" : null;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    @Nullable ReloadInstance runAgain(Minecraft game, LoadingOverlay failed, Collection<String> off) {
        Consumer<Optional<Throwable>> onFinish = findOnFinish(failed);
        if (onFinish == null || !(game.getResourceManager() instanceof ReloadableResourceManager manager)) {
            LOGGER.error("[Hotwire] the failed resource reload cannot run again; the game answers it");
            return null;
        }
        ReloadInstance[] again = new ReloadInstance[1];
        ResourceReload.startUnprofiled(() -> again[0] = manager.createReload(ReloadBands.getGameWorkers(), game,
                CompletableFuture.completedFuture(Unit.INSTANCE), game.getResourcePackRepository().openAllSelected()));
        this.ranAgain.add(again[0]);

        Consumer<Optional<Throwable>> once = makeOnce(onFinish);
        again[0].done().whenCompleteAsync((ended, thrown) -> once.accept(Optional.ofNullable(
                findFailure(again[0]))), game);
        ModViews.showOverlay(new LoadingOverlay(game, again[0], once, isFadingIn(failed)));
        LOGGER.info("[Hotwire] the resource reload runs again, with {} off", off);
        return again[0];
    }

    private static Consumer<Optional<Throwable>> makeOnce(Consumer<Optional<Throwable>> onFinish) {
        AtomicBoolean ran = new AtomicBoolean();
        return result -> {
            if (ran.compareAndSet(false, true)) {
                try {
                    onFinish.accept(result);
                } catch (RuntimeException e) {
                    LOGGER.error("[Hotwire] the game's end of the resource reload run again threw", e);
                }
            }
        };
    }

    static @Nullable Throwable findFailure(ReloadInstance reload) {
        CompletableFuture<?> done = reload.done();
        return done.isCompletedExceptionally() ? done.exceptionNow() : null;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Consumer<Optional<Throwable>> findOnFinish(LoadingOverlay overlay) {
        for (FieldSlots.Slot field : Fields.getDeclared(LoadingOverlay.class)) {
            try {
                if (!field.isStatic() && Consumer.class.isAssignableFrom(field.getType())) {
                    return (Consumer<Optional<Throwable>>) field.get(overlay);
                }
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }

    private static boolean isFadingIn(LoadingOverlay overlay) {
        for (FieldSlots.Slot field : Fields.getDeclared(LoadingOverlay.class)) {
            try {
                if (!field.isStatic() && field.getType() == boolean.class && field.get(overlay) instanceof Boolean on) {
                    return on;
                }
            } catch (IllegalAccessException e) {
                return false;
            }
        }
        return false;
    }
}
