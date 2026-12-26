package dev.moon.hotwire.fabric.mixin.core.blaze3d.pipeline;

//? if >=26.3 {
//? if >=26.4 {
/*import com.mojang.blaze3d.pipeline.GlslCompiler;
*///?} else {
import com.mojang.renderpearl.frontend.shaders.GlslCompiler;
//?}
import dev.moon.hotwire.jvm.StackRoom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GlslCompiler.class)
public abstract class GlslCompilerMixin {
    @Inject(method = "compileToSpv", at = @At("HEAD"), require = 0)
    private void hotwire$growStack(CallbackInfoReturnable<?> cir) {
        StackRoom.make();
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public abstract class GlslCompilerMixin {
}
*///?}
