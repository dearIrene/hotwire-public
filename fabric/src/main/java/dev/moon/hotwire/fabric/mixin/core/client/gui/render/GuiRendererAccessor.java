package dev.moon.hotwire.fabric.mixin.core.client.gui.render;

//? if >=1.21.6 {
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
//? if >=26.2 {
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mutable;
//?} else {
/*import com.mojang.blaze3d.vertex.ByteBufferBuilder;
*///?}
//? if >=26.1 {
import net.minecraft.client.renderer.state.gui.GuiRenderState;
//?} else {
/*import net.minecraft.client.gui.render.state.GuiRenderState;
*///?}

@Mixin(GuiRenderer.class)
public interface GuiRendererAccessor {
    @Accessor("pictureInPictureRenderers")
    Map<Class<?>, PictureInPictureRenderer<?>> hotwire$getPictureInPictureRenderers();

    @Accessor("renderState")
    GuiRenderState hotwire$getRenderState();

    @Accessor("draws")
    List<?> hotwire$getDraws();

    //? if <26.2 {
    /*@Accessor("meshesToDraw")
    List<?> hotwire$getMeshes();

    @Accessor("byteBufferBuilder")
    ByteBufferBuilder hotwire$getMeshBytes();
    *///?}

    @Mixin(GameRenderer.class)
    interface Owner {
        @Accessor("guiRenderer")
        GuiRenderer hotwire$getGuiRenderer();

        //? if >=26.2 {
        @Mutable
        @Accessor("mainRenderTarget")
        void hotwire$setMainRenderTarget(RenderTarget target);
        //?}
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public interface GuiRendererAccessor {
    @Mixin(Minecraft.class)
    interface Owner {
    }
}
*///?}
