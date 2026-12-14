package dev.moon.hotwire.fabric.screen;

//? if >=26.4 {
/*import net.minecraft.client.gui.GuiPipeline;
*///?} else if >=26.3 {
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
//?} else if >=1.21.6 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
*///?}
//? if >=26.1 {
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
//?} else if >=1.21.6 {
/*import net.minecraft.client.gui.render.state.GuiElementRenderState;
*///?}
//? if >=1.21.6 {
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.joml.Matrix3x2f;
import org.jspecify.annotations.Nullable;

final class StarsState implements GuiElementRenderState {
    private static final Matrix3x2f SCREEN = new Matrix3x2f();
    //? if >=26.4 {
    /*private final GuiPipeline pipeline;
    *///?} else {
    private final RenderPipeline pipeline;
    //?}
    private final float[] corners;
    private final int[] colours;
    private final int count;
    private final @Nullable ScreenRectangle scissorArea;
    private final @Nullable ScreenRectangle bounds;

    //? if >=26.4 {
    /*StarsState(GuiPipeline pipeline, float[] corners, int[] colours, int count,
    *///?} else {
    StarsState(RenderPipeline pipeline, float[] corners, int[] colours, int count,
    //?}
            @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds) {
        this.pipeline = pipeline;
        this.corners = corners;
        this.colours = colours;
        this.count = count;
        this.scissorArea = scissorArea;
        this.bounds = bounds;
    }

    @Override
    //? if >=26.4 {
    /*public GuiPipeline pipeline() {
    *///?} else {
    public RenderPipeline pipeline() {
    //?}
        return this.pipeline;
    }

    @Override
    public @Nullable ScreenRectangle scissorArea() {
        return this.scissorArea;
    }

    @Override
    public @Nullable ScreenRectangle bounds() {
        return this.bounds;
    }

    @Override
    public TextureSetup textureSetup() {
        return TextureSetup.noTexture();
    }

    //? if >=1.21.9 {
    @Override
    public void buildVertices(VertexConsumer consumer) {
        for (int i = 0; i < this.count; i++) {
            float x0 = this.corners[i * 4];
            float y0 = this.corners[i * 4 + 1];
            float x1 = this.corners[i * 4 + 2];
            float y1 = this.corners[i * 4 + 3];
            int colour = this.colours[i];
            consumer.addVertexWith2DPose(SCREEN, x1, y1).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x1, y0).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x0, y0).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x0, y1).setColor(colour);
        }
    }
    //?} else {
    /*@Override
    public void buildVertices(VertexConsumer consumer, float z) {
        for (int i = 0; i < this.count; i++) {
            float x0 = this.corners[i * 4];
            float y0 = this.corners[i * 4 + 1];
            float x1 = this.corners[i * 4 + 2];
            float y1 = this.corners[i * 4 + 3];
            int colour = this.colours[i];
            consumer.addVertexWith2DPose(SCREEN, x1, y1, z).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x1, y0, z).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x0, y0, z).setColor(colour);
            consumer.addVertexWith2DPose(SCREEN, x0, y1, z).setColor(colour);
        }
    }
    *///?}
}
//?} else {
/*final class StarsState {
    private StarsState() {
    }
}
*///?}
