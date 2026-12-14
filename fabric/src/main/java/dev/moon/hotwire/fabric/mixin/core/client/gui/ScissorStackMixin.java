package dev.moon.hotwire.fabric.mixin.core.client.gui;

//? if >=26.2 {
import dev.moon.hotwire.fabric.screen.ExactScissor;
import java.util.Deque;
import java.util.Iterator;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.gui.GuiGraphicsExtractor$ScissorStack")
public abstract class ScissorStackMixin {
    @Shadow
    @Final
    private Deque<ScreenRectangle> stack;

    @Shadow
    @Final
    private ScreenRectangle screenSize;

    @Inject(method = "push", at = @At("RETURN"), require = 0)
    private void hotwire$keepExactEdges(ScreenRectangle pushed, CallbackInfo ci) {
        if (ExactScissor.isIdle()) {
            return;
        }
        Iterator<ScreenRectangle> newest = this.stack.descendingIterator();
        if (!newest.hasNext()) {
            return;
        }
        ScreenRectangle kept = newest.next();

        if (kept.width() == 0 || kept.height() == 0) {
            return;
        }
        ScreenRectangle parent = newest.hasNext() ? newest.next() : this.screenSize;
        float[] exact = ExactScissor.pending();
        if (exact != null) {
            ExactScissor.remember(kept, exact, parent);
        } else {
            ExactScissor.rememberInside(kept, pushed, parent);
        }
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public abstract class ScissorStackMixin {
}
*///?}
