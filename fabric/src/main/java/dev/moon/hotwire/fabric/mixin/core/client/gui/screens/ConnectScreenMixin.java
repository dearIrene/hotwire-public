package dev.moon.hotwire.fabric.mixin.core.client.gui.screens;

import dev.moon.hotwire.fabric.HotwireClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ConnectScreen.class)
public abstract class ConnectScreenMixin {
    @Group(name = "profileBeforeJoin")
    @Inject(method = "startConnecting", at = @At("HEAD"), cancellable = true)
    private static void hotwire$switchProfileFirst(Screen parent, Minecraft game, ServerAddress address,
            ServerData server, boolean quickPlay, @Nullable TransferState transfer, CallbackInfo ci) {
        if (transfer == null && HotwireClient.holdJoin(server.ip,
                () -> ConnectScreen.startConnecting(parent, game, address, server, quickPlay, null))) {
            ci.cancel();
        }
    }
}
