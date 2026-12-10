package dev.moon.hotwire.fabric.mixin.core.network;

import dev.moon.hotwire.redefine.Tripwire;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.network.protocol.common.custom.CustomPacketPayload$1")
public abstract class OffPayloadMixin {
    private static final int MOST = 1 << 21;

    @org.spongepowered.asm.mixin.injection.Group(name = "dropOffPayload")
    @Inject(method = "findCodec", at = @At("RETURN"), cancellable = true)
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void hotwire$dropOffPayload(Identifier id, CallbackInfoReturnable<StreamCodec> cir) {
        if (!Tripwire.isAnyOff()) {
            return;
        }
        StreamCodec found = cir.getReturnValue();
        if (Tripwire.isWatched(id.getNamespace()) || (found != null && Tripwire.isOfOffMod(found.getClass()))) {
            cir.setReturnValue(DiscardedPayload.codec(id, MOST));
        }
    }
}
