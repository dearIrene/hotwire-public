package dev.moon.hotwire.fabric.mixin.core.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.registration.ClassAges;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ReloadableResourceManager.class)
public abstract class ReloadableResourceManagerMixin {
    @Group(name = "noteBegun")
    @Inject(method = "createReload", at = @At("RETURN"))
    private void hotwire$noteBegun(CallbackInfoReturnable<ReloadInstance> cir) {
        GameParts.getOngoingReload().onBegun(cir.getReturnValue());
        ClassAges.onReloadBegun();
        cir.getReturnValue().done().whenComplete((done, thrown) -> ClassAges.onReloadEnded());
    }

    @WrapWithCondition(method = "createReload", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/CloseableResourceManager;close()V"), require = 0)
    private boolean hotwire$isClosedNow(CloseableResourceManager old) {
        return GameParts.getOngoingReload().getOldPacks().isClosedNow(old::close);
    }
}
