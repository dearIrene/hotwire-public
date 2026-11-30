package dev.moon.hotwire.fabric.mixin.core.client.resources;

import dev.moon.hotwire.fabric.PackChoices;
import net.minecraft.server.packs.repository.PackRepository;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PackRepository.class)
public abstract class PackRepositoryReselectMixin {
    @Group(name = "reselectChosen")
    @Inject(method = "reload", at = @At("TAIL"))
    private void hotwire$selectChosen(CallbackInfo ci) {
        PackChoices.selectChosen((PackRepository) (Object) this);
    }
}
