package dev.moon.hotwire.fabric.version;

import net.minecraft.client.Minecraft;
//? if >=26.3 {
import com.mojang.renderpearl.api.GpuFormat;
//?} else if >=26.2 {
/*import com.mojang.blaze3d.GpuFormat;
*///?}
//? if >=26.2 {
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.systems.CommandEncoderAccessor;
import dev.moon.hotwire.fabric.mixin.core.client.gui.render.GuiRendererAccessor;
import dev.moon.hotwire.fabric.mixin.core.client.renderer.StagedVertexBufferAccessor;
import java.util.Objects;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
//?} else if >=26.1 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.opengl.GlCommandEncoderAccessor;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.systems.CommandEncoderAccessor;
import org.lwjgl.opengl.GL11C;
*///?} else if >=1.21.5 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.opengl.GlCommandEncoderAccessor;
import org.lwjgl.opengl.GL11C;
*///?}
//? if >=1.21.6 && <26.2 {
/*import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import dev.moon.hotwire.fabric.mixin.core.client.gui.render.GuiRendererAccessor;
*///?}

public final class Frames {
    //? if >=26.2 {
    private static @Nullable RenderTarget ownTarget;
    private static boolean leftIn;
    //?}

    private Frames() {
    }

    public static void noteTarget(Minecraft game) {
        //? if >=26.2 {
        RenderTarget now = game.gameRenderer.mainRenderTarget();
        leftIn = !(now instanceof MainTarget);
        if (!leftIn) {
            ownTarget = now;
        }
        //?}
    }

    public static boolean putTargetBack(Minecraft game) {
        //? if >=26.2 {
        if (ownTarget == null || game.gameRenderer.mainRenderTarget() instanceof MainTarget) {
            return false;
        }
        ((GuiRendererAccessor.Owner) game.gameRenderer).hotwire$setMainRenderTarget(ownTarget);
        return leftIn;
        //?} else {
        /*return false;
        *///?}
    }

    public static boolean isLeftOpen(Minecraft game) {
        //? if >=26.2 {
        return game.windowSurface().isAcquired();
        //?} else {
        /*return false;
        *///?}
    }

    public static void endOnSurface(Minecraft game) {
        //? if >=26.2 {
        RenderTarget drawn = game.gameRenderer.mainRenderTarget();

        RenderTarget blank = drawn.getColorTextureView() == null && game.windowSurface().isAcquired() ? makeBlank()
                : null;
        GpuTextureView view = (blank == null ? drawn : blank).getColorTextureView();
        if (game.windowSurface().isAcquired() && view != null) {
            try {
                game.windowSurface().blitFromTexture(RenderSystem.getDevice().createCommandEncoder(), view);
            } catch (IllegalStateException alreadyBlitted) {
            }
        }
        try {
            RenderSystem.getDevice().createCommandEncoder().submit();
        } catch (IllegalStateException closed) {
            if (!String.valueOf(closed.getMessage()).contains("closed Submission")) {
                throw closed;
            }
        } finally {
            if (game.windowSurface().isAcquired()) {
                game.windowSurface().present();
            }
            if (blank != null) {
                blank.destroyBuffers();
            }
        }
        //?} else if >=26.1 {
        /*RenderSystem.flipFrame(null);
        *///?} else if >=1.21.11 {
        /*RenderSystem.flipFrame(game.getWindow(), null);
        *///?}
    }

    //? if >=26.2 {
    private static RenderTarget makeBlank() {
        //? if >=26.3 {
        RenderTarget blank = new TextureTarget("Hotwire blank", 1, 1, GpuFormat.RGBA8_UNORM, null);
        //?} else {
        /*RenderTarget blank = new TextureTarget("Hotwire blank", 1, 1, false, GpuFormat.RGBA8_UNORM);
        *///?}
        RenderSystem.getDevice().createCommandEncoder().clearColorTexture(
                Objects.requireNonNull(blank.getColorTexture()), new Vector4f(0, 0, 0, 1));
        return blank;
    }
    //?}

    public static void resetStaged(Minecraft game) {
        //? if >=26.2 {
        resetStaged(game.gameRenderer.renderBuffers().stagedVertexBuffer());
        GuiRenderer gui = ((GuiRendererAccessor.Owner) game.gameRenderer).hotwire$getGuiRenderer();
        resetStaged(((StagedVertexBufferAccessor.Gui) gui).hotwire$getVertexBuffer());
        ((GuiRendererAccessor) gui).hotwire$getDraws().clear();
        ((GuiRendererAccessor) gui).hotwire$getRenderState().reset();
        //?} else if >=1.21.6 {
        /*GuiRendererAccessor gui = (GuiRendererAccessor) ((GuiRendererAccessor.Owner) game.gameRenderer)
                .hotwire$getGuiRenderer();
        gui.hotwire$getDraws().clear();
        gui.hotwire$getMeshes().clear();
        gui.hotwire$getRenderState().reset();
        empty(gui.hotwire$getMeshBytes());
        *///?}
    }

    //? if >=26.2 {
    private static void resetStaged(StagedVertexBuffer staged) {
        StagedVertexBufferAccessor parts = (StagedVertexBufferAccessor) staged;
        staged.endDraw();
        parts.hotwire$setLastVertexBuilder(null);
        parts.hotwire$setLastBuildingDraw(null);
        empty(parts.hotwire$getStagingBuffer());
    }
    //?}

    //? if >=1.21.6 {
    private static void empty(ByteBufferBuilder bytes) {
        bytes.discard();
        ByteBufferBuilder.Result unbuilt = bytes.build();
        if (unbuilt != null) {
            unbuilt.close();
        }
    }
    //?}

    public static void endRenderPass() {
        //? if >=26.2 {
        if (RenderSystem.getDevice().createCommandEncoder() instanceof CommandEncoderAccessor encoder
                && encoder.hotwire$isInRenderPass()) {
            encoder.hotwire$submitRenderPass();
        }
        //?} else if >=1.21.5 && <26.1 {
        /*if (RenderSystem.getDevice().createCommandEncoder() instanceof GlCommandEncoderAccessor encoder) {
            if (encoder.hotwire$isInRenderPass()) {
                encoder.hotwire$finishRenderPass();
            }
            GL11C.glFlush();
        }
        *///?} else if >=26.1 && <26.2 {
        /*if (((CommandEncoderAccessor) RenderSystem.getDevice().createCommandEncoder()).hotwire$getBackend()
                instanceof GlCommandEncoderAccessor encoder) {
            if (encoder.hotwire$isInRenderPass()) {
                encoder.hotwire$finishRenderPass();
            }
            GL11C.glFlush();
        }
        *///?}
    }
}
