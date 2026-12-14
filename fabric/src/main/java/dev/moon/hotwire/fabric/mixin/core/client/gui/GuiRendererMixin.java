package dev.moon.hotwire.fabric.mixin.core.client.gui;

//? if >=26.3 {
import com.mojang.renderpearl.api.commands.RenderPass;
//?} else if >=26.2 {
/*import com.mojang.blaze3d.systems.RenderPass;
*///?}
//? if >=26.2 {
import dev.moon.hotwire.fabric.screen.ExactScissor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.state.WindowRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GuiRenderer.class)
public abstract class GuiRendererMixin {
    @Inject(method = "enableScissor", at = @At("HEAD"), cancellable = true, require = 0)
    private void hotwire$useExactEdges(ScreenRectangle rectangle, RenderPass pass, CallbackInfo ci) {
        float[] exact = ExactScissor.exact(rectangle);
        if (exact == null) {
            return;
        }
        WindowRenderState window = Minecraft.getInstance().gameRenderer.gameRenderState().windowRenderState;
        int scale = window.guiScale;
        int left = Math.round(exact[0] * scale);
        int top = Math.round(exact[1] * scale);
        int right = Math.min(Math.round(exact[2] * scale), window.width);
        int bottom = Math.min(Math.round(exact[3] * scale), window.height);

        int wide = Math.max(1, right - left);
        int tall = Math.max(1, bottom - top);
        int fromLeft = Math.max(0, Math.min(left, window.width - wide));
        int fromBottom = Math.max(0, window.height - Math.max(bottom, top + tall));
        pass.enableScissor(fromLeft, fromBottom, wide, tall);
        ci.cancel();
    }

    @Inject(method = "scissorChanged", at = @At("RETURN"), cancellable = true, require = 0)
    private void hotwire$splitByExactEdges(ScreenRectangle previous, ScreenRectangle current,
            CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue() && !ExactScissor.isSame(previous, current)) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "endFrame", at = @At("TAIL"), require = 0)
    private void hotwire$forgetExactEdges(CallbackInfo ci) {
        ExactScissor.endFrame();
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public abstract class GuiRendererMixin {
}
*///?}
