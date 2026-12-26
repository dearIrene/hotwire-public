package dev.moon.hotwire.fabric.mixin.core.network;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.moon.hotwire.fabric.OffPackets;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.network.protocol.common.custom.CustomPacketPayload$1")
public abstract class OffPayloadMixin {
    @org.spongepowered.asm.mixin.injection.Group(name = "dropOffPayload")
    @ModifyExpressionValue(method = "decode(Lnet/minecraft/network/FriendlyByteBuf;)Lnet/minecraft/network/protocol/"
            + "common/custom/CustomPacketPayload;", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/"
            + "protocol/common/custom/CustomPacketPayload$1;findCodec(Lnet/minecraft/resources/Identifier;)"
            + "Lnet/minecraft/network/codec/StreamCodec;"))
    @SuppressWarnings("rawtypes")
    private StreamCodec hotwire$dropOffPayload(StreamCodec found, @Local Identifier id) {
        return OffPackets.findCodec(id, found);
    }
}
