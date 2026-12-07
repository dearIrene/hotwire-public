package dev.moon.hotwire.fabric.mixin.core.client.multiplayer;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import dev.moon.hotwire.fabric.registration.LoginMoment;
import dev.moon.hotwire.redefine.StartArguments;
import dev.moon.hotwire.registration.ClientPacketListenerExtension;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin implements ClientPacketListenerExtension {
    //? if <26.4 {
    @Unique
    private @Nullable ClientboundCommandsPacket hotwire$commands;

    @Shadow
    public abstract void handleCommands(ClientboundCommandsPacket packet);
    //?}

    @Group(name = "tellDisconnectOnGameThread")
    @Inject(method = "close", at = @At("HEAD"))
    private void hotwire$tellDisconnectOnGameThread(CallbackInfo ci) {
        GameParts.getDisconnects().tellAtLeave(Minecraft.getInstance());
    }

    //? if <26.4 {
    @Group(name = "onReceived")
    @Inject(method = "handleCommands", at = @At("HEAD"))
    private void hotwire$onReceived(ClientboundCommandsPacket packet, CallbackInfo ci) {
        this.hotwire$commands = packet;
    }

    @Group(name = "readServerTree")
    @WrapMethod(method = "handleCommands")
    private void hotwire$readServerTree(ClientboundCommandsPacket packet, Operation<Void> original) {
        CommandRecorder.runForServerTree(() -> original.call(packet));
    }
    //?}

    @Group(name = "saveLogin")
    @Inject(method = "handleLogin", at = @At("RETURN"))
    private void hotwire$saveLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
        StartArguments.save(Type.getInternalName(ClientPacketListener.class) + "." + LoginMoment.NAME
                + Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(ClientboundLoginPacket.class)), packet);
    }

    @Override
    public void hotwire$resendCommands() {
        //? if >=26.4 {
        /*ClientboundCommandsPacket packet = GameParts.getCommands().getLastClientTree();
        if (packet != null) {
            ((net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl) (Object) this).handleCommands(packet);
        }
        *///?} else {
        ClientboundCommandsPacket packet = this.hotwire$commands;
        if (packet != null) {
            this.handleCommands(packet);
        }
        //?}
    }
}
