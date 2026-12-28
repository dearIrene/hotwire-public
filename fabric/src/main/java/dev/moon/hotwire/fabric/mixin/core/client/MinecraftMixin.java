package dev.moon.hotwire.fabric.mixin.core.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.moon.hotwire.engine.CrashGuard;
import dev.moon.hotwire.fabric.CrashReports;
import dev.moon.hotwire.fabric.FirstMenu;
import dev.moon.hotwire.fabric.FrameRecovery;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.OpenWorld;
import dev.moon.hotwire.fabric.PackChoices;
//? if >=1.21.2 {
import dev.moon.hotwire.fabric.ResourceReload;
//?}
import dev.moon.hotwire.add.TickEnd;
import dev.moon.hotwire.fabric.HotwireClient;
import dev.moon.hotwire.fabric.registration.ClosedWorldHolders;
import dev.moon.hotwire.fabric.registration.GameHold;
import dev.moon.hotwire.fabric.registration.WorldSetMoment;
import dev.moon.hotwire.fabric.registration.WorldTintCaches;
import dev.moon.hotwire.fabric.screen.HoldFrame;
import dev.moon.hotwire.fabric.version.Frames;
import dev.moon.hotwire.redefine.StartArguments;
import dev.moon.hotwire.report.StartWatch;
import dev.moon.hotwire.switching.CrashPolicy;
import net.minecraft.CrashReport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.main.GameConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @org.spongepowered.asm.mixin.injection.Group(name = "saveConfig")
    @Inject(method = "<init>", at = @At("RETURN"))
    private void hotwire$saveConfig(GameConfig config, CallbackInfo ci) {
        StartArguments.save(Type.getInternalName(Minecraft.class) + ".<init>"
                + Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(GameConfig.class)), config);
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "saveLevel")
    @Inject(method = "updateLevelInEngines(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("HEAD"))
    private void hotwire$saveLevel(ClientLevel level, CallbackInfo ci) {
        WorldSetMoment.save(level);
    }

    @Inject(method = "run", at = @At("RETURN"), require = 0)
    private void hotwire$noteStop(CallbackInfo ci) {
        if (!CrashReports.isGoingDown()) {
            StartWatch.noteStop();
        }
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "edgeOfInnerTick")
    @Inject(method = "runTick(Z)V", at = @At("HEAD"))
    private void hotwire$edgeOfInnerTick(boolean advance, CallbackInfo ci) {
        if (!advance) {
            GameParts.getHoldWork().runAtFrameEdge();
        }
    }

    //? if >=26.1 {
    @org.spongepowered.asm.mixin.injection.Group(name = "edgeOfInnerFrame")
    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"))
    private void hotwire$edgeOfInnerFrame(boolean advance, CallbackInfo ci) {
        if (!advance) {
            GameParts.getHoldWork().runAtFrameEdge();
        }
    }
    //?}

    @org.spongepowered.asm.mixin.injection.Group(name = "catchFrameThrow")
    @WrapOperation(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runTick(Z)V"))
    @SuppressWarnings("checkstyle:IllegalCatch")
    private void hotwire$catchFrameThrow(Minecraft game, boolean advance, Operation<Void> original) {
        this.hotwire$catchFrameThrow$before();
        try {
            original.call(game, advance);
        } catch (RuntimeException | Error e) {
            this.hotwire$catchFrameThrow$threw(e);
        }
    }

    @Unique
    private void hotwire$catchFrameThrow$before() {
        Minecraft game = (Minecraft) (Object) this;
        OpenWorld.note(game);
        FrameRecovery.endLeftOpen(game);
        GameParts.getHoldWork().runAtFrameEdge();
        GameParts.getDisconnects().tellAtFrame(game);
        FirstMenu.check();
        Frames.noteTarget(game);

        FrameRecovery.leaveIfHalfJoined(game);
    }

    @Unique
    private void hotwire$catchFrameThrow$threw(Throwable e) {
        if (!FrameRecovery.recover((Minecraft) (Object) this, e)) {
            hotwire$giveBack(e);
        }
    }

    @Unique
    private static void hotwire$giveBack(Throwable e) {
        if (e instanceof RuntimeException unchecked) {
            throw unchecked;
        }
        throw (Error) e;
    }

    //? if >=1.21.2 {
    @org.spongepowered.asm.mixin.injection.Group(name = "skipRecoveryForAddedAssets")
    @Inject(method = "triggerResourcePackRecovery", at = @At("HEAD"), cancellable = true)
    private void hotwire$skipRecoveryForAddedAssets(Exception cause, CallbackInfo ci) {
        if (ResourceReload.isAwaitingAssets()) {
            ResourceReload.noteRecoverySkipped(cause);
            ci.cancel();
        }
    }
    //?}

    @org.spongepowered.asm.mixin.injection.Group(name = "runFailedReloadAgain")
    @Inject(method = "rollbackResourcePacks", at = @At("HEAD"), cancellable = true)
    private void hotwire$runFailedReloadAgain(CallbackInfo ci) {
        if (GameParts.getReloadFailures().runAgainOnFailure()) {
            ci.cancel();
        }
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "notePackChoice")
    @Inject(method = "clearResourcePacksOnError", at = @At("HEAD"))
    private void hotwire$notePackChoice(CallbackInfo ci, @Local(argsOnly = true) Throwable cause) {
        PackChoices.note(((Minecraft) (Object) this).options, cause);
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "keepPackChoice")
    @WrapOperation(method = "clearResourcePacksOnError", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Options;save()V"))
    private void hotwire$savePackChoice(Options options, Operation<Void> save) {
        if (!PackChoices.putBack(options)) {
            save.call(options);
        }
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "catchDelayedCrash")
    @Inject(method = "delayCrash", at = @At("HEAD"), cancellable = true)
    private void hotwire$catchDelayedCrash(CrashReport report, CallbackInfo ci) {
        if (CrashGuard.handle(report.getException(), CrashPolicy.Site.FRAME)) {
            ci.cancel();
        }
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "markClosed")
    @Inject(method = "close", at = @At("HEAD"))
    private void hotwire$markClosed(CallbackInfo ci) {
        CrashReports.markClosing();
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "markGoingDown")
    @Inject(method = "emergencySaveAndCrash", at = @At("HEAD"))
    private void hotwire$markGoingDown(CrashReport report, CallbackInfo ci) {
        CrashReports.markGoingDown();
    }

    @Inject(method = "emergencySaveAndCrash", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;emergencySave()V"), require = 0)
    private void hotwire$saveReportFirst(CrashReport report, CallbackInfo ci) {
        CrashReports.saveBeforeWorld(report, ((Minecraft) (Object) this).gameDirectory);
    }

    @Inject(method = "emergencySaveAndCrash", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;emergencySave()V", shift = At.Shift.AFTER), require = 0)
    private void hotwire$tellAfterWorld(CrashReport report, CallbackInfo ci) {
        CrashReports.tellAfterWorld();
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "markGoingDownAtStart")
    @Inject(method = "crash", at = @At("HEAD"))
    private static void hotwire$markGoingDownAtStart(CallbackInfo ci) {
        CrashReports.markGoingDown();
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "releaseForCrash")
    @Inject(method = "emergencySave", at = @At("HEAD"))
    private void hotwire$releaseForCrash(CallbackInfo ci) {
        GameHold.releaseForCrash();
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "catchTickThrow")
    @WrapOperation(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V"))
    @SuppressWarnings("checkstyle:IllegalCatch")
    private void hotwire$catchTickThrow(Minecraft game, Operation<Void> original) {
        if (this.hotwire$catchTickThrow$before()) {
            return;
        }
        try {
            original.call(game);
            this.hotwire$catchTickThrow$after();
        } catch (RuntimeException | Error e) {
            this.hotwire$catchTickThrow$threw(e);
        }
        this.hotwire$catchTickThrow$end();
    }

    @Unique
    private boolean hotwire$catchTickThrow$before() {
        return FrameRecovery.leaveIfHalfJoined((Minecraft) (Object) this);
    }

    @Unique
    private void hotwire$catchTickThrow$after() {
        HoldFrame.onGameTick();
    }

    @Unique
    private void hotwire$catchTickThrow$threw(Throwable e) {
        if (!FrameRecovery.leaveIfHalfJoined((Minecraft) (Object) this)
                && !CrashGuard.handle(e, CrashPolicy.Site.FRAME)) {
            hotwire$giveBack(e);
        }
    }

    @Unique
    private void hotwire$catchTickThrow$end() {
        Minecraft game = (Minecraft) (Object) this;
        TickEnd.runDue();
        GameParts.getBackgroundReload().tick();
        GameParts.getOngoingReload().tick();
        HotwireClient.tickPlayers();
        WorldTintCaches.tick(game);
        ClosedWorldHolders.tick(game);
    }
}
