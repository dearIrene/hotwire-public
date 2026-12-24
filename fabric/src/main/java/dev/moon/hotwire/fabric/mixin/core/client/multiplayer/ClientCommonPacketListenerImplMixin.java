package dev.moon.hotwire.fabric.mixin.core.client.multiplayer;

//? if >=26.4 {
/*import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
*///?}
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.WorldCloseNotice;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerImplMixin {
    @Inject(method = "onPacketError", at = @At("HEAD"), require = 0)
    private void hotwire$onPacketError(Packet<?> packet, Exception thrown, CallbackInfo ci) {
        WorldCloseNotice.noteThrown(thrown);
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"), require = 0)
    private void hotwire$onDisconnect(DisconnectionDetails details, CallbackInfo ci) {
        WorldCloseNotice.onDisconnect(details.reason().getString());
        GameParts.getCommands().setLastClientTree(null);
    }

    //? if >=26.4 {
    /*// The server's command tree, kept past the configuration's hand-over to the game's listener for a rebuild of the
    @org.spongepowered.asm.mixin.injection.Group(name = "readServerTree")
    @WrapMethod(method = "handleCommands")
    private void hotwire$readServerTree(ClientboundCommandsPacket packet, Operation<Void> original) {
        GameParts.getCommands().setLastClientTree(packet);
        CommandRecorder.runForServerTree(() -> original.call(packet));
    }
    *///?}
}
