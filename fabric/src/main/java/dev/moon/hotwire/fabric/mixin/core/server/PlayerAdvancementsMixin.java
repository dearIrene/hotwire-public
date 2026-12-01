package dev.moon.hotwire.fabric.mixin.core.server;

import dev.moon.hotwire.fabric.OffModProgress;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.resources.Identifier;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.ServerAdvancementManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin {
    @Unique
    private final Map<Identifier, AdvancementProgress> hotwire$carried = new LinkedHashMap<>();

    @Inject(method = "applyFrom", at = @At("HEAD"), require = 0)
    private void hotwire$carryOffMods(ServerAdvancementManager manager, @Coerce Object data, CallbackInfo ci) {
        this.hotwire$carried.clear();
        OffModProgress.read();
        ((PlayerAdvancementsDataAccessor) data).hotwire$getMap().forEach((id, progress) -> {
            if (manager.get(id) == null && OffModProgress.isOfOffMod(id.getNamespace())) {
                this.hotwire$carried.put(id, progress);
            }
        });
    }

    @ModifyArg(method = "asData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/PlayerAdvancements$Data;<init>(Ljava/util/Map;)V"), require = 0)
    private Map<Identifier, AdvancementProgress> hotwire$writeCarried(Map<Identifier, AdvancementProgress> map) {
        this.hotwire$carried.forEach(map::putIfAbsent);
        return map;
    }
}
