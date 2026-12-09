package dev.moon.hotwire.fabric.mixin.core.fabric.client.rendering;

//? if >=1.21.6 && <26.1 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.moon.hotwire.fabric.version.PictureInPicture;
import net.fabricmc.fabric.api.client.rendering.v1.SpecialGuiElementRegistry;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}
//? if >=1.21.6 && <26.1 {
/*import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
*///?}
//? if >=1.21.9 && <26.1 {
/*import net.minecraft.client.renderer.SubmitNodeCollector;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.rendering.SpecialGuiElementRegistryImpl", remap = false)
public abstract class SpecialGuiElementRegistryImplMixin {
    //? if >=1.21.6 && <26.1 {
    /*@org.spongepowered.asm.mixin.injection.Group(name = "registerLate")
    @Inject(method = "register", at = @At("HEAD"), cancellable = true)
    private static void hotwire$registerLate(SpecialGuiElementRegistry.Factory factory, CallbackInfo ci) {
        if (PictureInPicture.registerLate(factory)) {
            ci.cancel();
        }
    }

    @org.spongepowered.asm.mixin.injection.Group(name = "recordContext")
    @WrapOperation(method = "onReady", at = @At(value = "INVOKE", target = "Lnet/fabricmc/fabric/api/client/rendering/"
            + "v1/SpecialGuiElementRegistry$Factory;createSpecialRenderer"))
    private static PictureInPictureRenderer<?> hotwire$recordContext(SpecialGuiElementRegistry.Factory factory,
            SpecialGuiElementRegistry.Context context, Operation<PictureInPictureRenderer<?>> create) {
        PictureInPicture.onMade(context);
        return create.call(factory, context);
    }
    *///?}
    //? if >=1.21.6 && <1.21.9 {
    /*@org.spongepowered.asm.mixin.injection.Group(name = "keepArguments")
    @Inject(method = "onReady", at = @At("HEAD"))
    private static void hotwire$keepArguments(Minecraft client, MultiBufferSource.BufferSource vertexConsumers,
            Map<?, ?> renderers, CallbackInfo ci) {
        PictureInPicture.onReady(client, vertexConsumers);
    }
    *///?}
    //? if >=1.21.9 && <26.1 {
    /*@org.spongepowered.asm.mixin.injection.Group(name = "keepArgumentsAndQueue")
    @Inject(method = "onReady", at = @At("HEAD"))
    private static void hotwire$keepArguments(Minecraft client, MultiBufferSource.BufferSource vertexConsumers,
            SubmitNodeCollector queue, Map<?, ?> renderers, CallbackInfo ci) {
        PictureInPicture.onReady(client, vertexConsumers, queue);
    }
    *///?}
}
