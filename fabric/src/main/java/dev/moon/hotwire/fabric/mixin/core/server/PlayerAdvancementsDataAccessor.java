package dev.moon.hotwire.fabric.mixin.core.server;

import java.util.Map;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.server.PlayerAdvancements$Data")
public interface PlayerAdvancementsDataAccessor {
    @Accessor("map")
    Map<Identifier, AdvancementProgress> hotwire$getMap();
}
