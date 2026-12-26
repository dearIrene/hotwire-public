package dev.moon.hotwire.fabric;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;

public final class OffPackets {
    private static final int MOST = 1 << 21;

    private OffPackets() {
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static StreamCodec findCodec(Identifier id, StreamCodec found) {
        return Tripwire.isAnyOff() && isOfOffMod(id.getNamespace(), found) ? DiscardedPayload.codec(id, MOST) : found;
    }

    private static boolean isOfOffMod(String namespace, Object codec) {
        if (Tripwire.isWatched(namespace) || Owners.isOfOffMod(codec.getClass())) {
            return true;
        }
        if (FabricLoader.getInstance().isModLoaded(namespace)) {
            return false;
        }

        for (FieldSlots.Slot part : Fields.getReferenceFields(codec.getClass(), false)) {
            try {
                Object held = part.get(codec);
                if (held != null && Owners.isOfOffMod(held.getClass())) {
                    return true;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
            }
        }
        return false;
    }
}
