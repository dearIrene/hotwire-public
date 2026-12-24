package dev.moon.hotwire.fabric.mixin.core.network;

import dev.moon.hotwire.fabric.WorldCloseNotice;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ConnectionMixin {
    @Inject(method = "exceptionCaught", at = @At("HEAD"), require = 0)
    private void hotwire$onExceptionCaught(ChannelHandlerContext context, Throwable thrown, CallbackInfo ci) {
        WorldCloseNotice.noteThrown(thrown);
    }
}
