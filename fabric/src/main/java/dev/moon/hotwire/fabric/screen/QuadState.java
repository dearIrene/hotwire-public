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

//? if >=26.4 {
/*record QuadState(GuiPipeline pipeline, TextureSetup textureSetup, Matrix3x2f pose, float x1, float y1, float x2,
*///?} else {
record QuadState(RenderPipeline pipeline, TextureSetup textureSetup, Matrix3x2f pose, float x1, float y1, float x2,
//?}
        float y2, float x3, float y3, float x4, float y4, int col1, int col2, int col3, int col4, float u0, float v0,
        float u1, float v1, @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds)
        implements GuiElementRenderState {
    //? if >=26.4 {
    /*QuadState(GuiPipeline pipeline, Matrix3x2f pose, float x1, float y1, float x2, float y2, float x3, float y3,
    *///?} else {
    QuadState(RenderPipeline pipeline, Matrix3x2f pose, float x1, float y1, float x2, float y2, float x3, float y3,
    //?}
            float x4, float y4, int col1, int col2, int col3, int col4, @Nullable ScreenRectangle scissor) {
        this(pipeline, TextureSetup.noTexture(), pose, x1, y1, x2, y2, x3, y3, x4, y4, col1, col2, col3, col4, 0, 0, 0,
                0, scissor, findBounds(x1, y1, x2, y2, x3, y3, x4, y4, pose, scissor));
    }

    //? if >=26.4 {
    /*QuadState(GuiPipeline pipeline, TextureSetup texture, Matrix3x2f pose, float x0, float y0, float x1, float y1,
    *///?} else {
    QuadState(RenderPipeline pipeline, TextureSetup texture, Matrix3x2f pose, float x0, float y0, float x1, float y1,
    //?}
            float u0, float v0, float u1, float v1, int col1, int col2, int col3, int col4,
            @Nullable ScreenRectangle scissor) {
        this(pipeline, texture, pose, x0, y0, x0, y1, x1, y1, x1, y0, col1, col2, col3, col4, u0, v0, u1, v1, scissor,
                findBounds(x0, y0, x0, y1, x1, y1, x1, y0, pose, scissor));
    }
//?}

    //? if >=1.21.9 {
    @Override
    public void buildVertices(VertexConsumer consumer) {
        consumer.addVertexWith2DPose(this.pose, this.x3, this.y3).setUv(this.u1, this.v1).setColor(this.col3);
        consumer.addVertexWith2DPose(this.pose, this.x4, this.y4).setUv(this.u1, this.v0).setColor(this.col4);
        consumer.addVertexWith2DPose(this.pose, this.x1, this.y1).setUv(this.u0, this.v0).setColor(this.col1);
        consumer.addVertexWith2DPose(this.pose, this.x2, this.y2).setUv(this.u0, this.v1).setColor(this.col2);
    }
    //?} else if >=1.21.6 {
    /*@Override
    public void buildVertices(VertexConsumer consumer, float z) {
        consumer.addVertexWith2DPose(this.pose, this.x3, this.y3, z).setUv(this.u1, this.v1).setColor(this.col3);
        consumer.addVertexWith2DPose(this.pose, this.x4, this.y4, z).setUv(this.u1, this.v0).setColor(this.col4);
        consumer.addVertexWith2DPose(this.pose, this.x1, this.y1, z).setUv(this.u0, this.v0).setColor(this.col1);
        consumer.addVertexWith2DPose(this.pose, this.x2, this.y2, z).setUv(this.u0, this.v1).setColor(this.col2);
    }
    *///?}

//? if >=1.21.6 {
    private static @Nullable ScreenRectangle findBounds(float x1, float y1, float x2, float y2, float x3, float y3,
            float x4, float y4, Matrix3x2f pose, @Nullable ScreenRectangle scissor) {
        int left = (int) Math.floor(Math.min(Math.min(x1, x2), Math.min(x3, x4)));
        int top = (int) Math.floor(Math.min(Math.min(y1, y2), Math.min(y3, y4)));
        int right = (int) Math.ceil(Math.max(Math.max(x1, x2), Math.max(x3, x4)));
        int bottom = (int) Math.ceil(Math.max(Math.max(y1, y2), Math.max(y3, y4)));
        ScreenRectangle box = new ScreenRectangle(left, top, right - left, bottom - top).transformMaxBounds(pose);
        return scissor != null ? scissor.intersection(box) : box;
    }
}
//?} else {
/*final class QuadState {
    private QuadState() {
    }
}
*///?}
