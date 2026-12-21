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
//? if >=1.21.6 && <26.4 {
import net.minecraft.client.renderer.RenderPipelines;
//?}
//? if >=1.21.6 {
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.joml.Matrix3x2f;
import org.joml.Vector2f;
import org.jspecify.annotations.Nullable;

final class QuadsState implements GuiElementRenderState {
    private static final Matrix3x2f SCREEN = new Matrix3x2f();
    private static final Vector2f AT = new Vector2f();
    private final boolean textured;
    private final TextureSetup textureSetup;
    private final @Nullable ScreenRectangle scissorArea;

    private float[] corners = new float[64];
    private float[] uvs = new float[32];
    private int[] colours = new int[32];
    private int count;
    private int left = Integer.MAX_VALUE;
    private int top = Integer.MAX_VALUE;
    private int right = Integer.MIN_VALUE;
    private int bottom = Integer.MIN_VALUE;

    QuadsState(boolean textured, TextureSetup textureSetup, @Nullable ScreenRectangle scissorArea) {
        this.textured = textured;
        this.textureSetup = textureSetup;
        this.scissorArea = scissorArea;
    }

    boolean takes(TextureSetup texture, @Nullable ScreenRectangle scissor) {
        return this.textureSetup.equals(texture) && Objects.equals(this.scissorArea, scissor);
    }

    boolean isEmpty() {
        return this.count == 0;
    }

    void add(Matrix3x2f pose, float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, int col1,
            int col2, int col3, int col4, float u0, float v0, float u1, float v1) {
        int boxLeft = (int) Math.floor(Math.min(Math.min(x1, x2), Math.min(x3, x4)));
        int boxTop = (int) Math.floor(Math.min(Math.min(y1, y2), Math.min(y3, y4)));
        int boxRight = (int) Math.ceil(Math.max(Math.max(x1, x2), Math.max(x3, x4)));
        int boxBottom = (int) Math.ceil(Math.max(Math.max(y1, y2), Math.max(y3, y4)));
        ScreenRectangle box = new ScreenRectangle(boxLeft, boxTop, boxRight - boxLeft, boxBottom - boxTop)
                .transformMaxBounds(pose);
        if (!this.cover(box.left(), box.top(), box.right(), box.bottom())) {
            return;
        }
        int at = this.makeRoom();
        this.place(pose, x1, y1, at * 8);
        this.place(pose, x2, y2, at * 8 + 2);
        this.place(pose, x3, y3, at * 8 + 4);
        this.place(pose, x4, y4, at * 8 + 6);
        this.fill(at, col1, col2, col3, col4, u0, v0, u1, v1);
    }

    void addOnScreen(float x0, float y0, float x1, float y1, int argb) {
        if (!this.cover((int) Math.floor(x0), (int) Math.floor(y0), (int) Math.ceil(x1), (int) Math.ceil(y1))) {
            return;
        }
        int at = this.makeRoom();
        float[] into = this.corners;
        into[at * 8] = x0;
        into[at * 8 + 1] = y0;
        into[at * 8 + 2] = x0;
        into[at * 8 + 3] = y1;
        into[at * 8 + 4] = x1;
        into[at * 8 + 5] = y1;
        into[at * 8 + 6] = x1;
        into[at * 8 + 7] = y0;
        this.fill(at, argb, argb, argb, argb, 0, 0, 0, 0);
    }

    private boolean cover(int boxLeft, int boxTop, int boxRight, int boxBottom) {
        ScreenRectangle clip = this.scissorArea;
        if (clip != null) {
            boxLeft = Math.max(boxLeft, clip.left());
            boxTop = Math.max(boxTop, clip.top());
            boxRight = Math.min(boxRight, clip.right());
            boxBottom = Math.min(boxBottom, clip.bottom());
            if (boxLeft >= boxRight || boxTop >= boxBottom) {
                return false;
            }
        }
        this.left = Math.min(this.left, boxLeft);
        this.top = Math.min(this.top, boxTop);
        this.right = Math.max(this.right, boxRight);
        this.bottom = Math.max(this.bottom, boxBottom);
        return true;
    }

    private int makeRoom() {
        int at = this.count++;
        if (at * 4 == this.colours.length) {
            this.corners = Arrays.copyOf(this.corners, at * 16);
            this.uvs = Arrays.copyOf(this.uvs, at * 8);
            this.colours = Arrays.copyOf(this.colours, at * 8);
        }
        return at;
    }

    private void place(Matrix3x2f pose, float x, float y, int at) {
        pose.transformPosition(x, y, AT);
        this.corners[at] = AT.x;
        this.corners[at + 1] = AT.y;
    }

    private void fill(int at, int col1, int col2, int col3, int col4, float u0, float v0, float u1, float v1) {
        this.colours[at * 4] = col1;
        this.colours[at * 4 + 1] = col2;
        this.colours[at * 4 + 2] = col3;
        this.colours[at * 4 + 3] = col4;
        this.uvs[at * 4] = u0;
        this.uvs[at * 4 + 1] = v0;
        this.uvs[at * 4 + 2] = u1;
        this.uvs[at * 4 + 3] = v1;
    }

    @Override
    //? if >=26.4 {
    /*public GuiPipeline pipeline() {
        return this.textured ? GuiPipeline.TEXTURED : GuiPipeline.DEFAULT;
    }
    *///?} else {
    public RenderPipeline pipeline() {
        return this.textured ? RenderPipelines.GUI_TEXTURED : RenderPipelines.GUI;
    }
    //?}

    @Override
    public TextureSetup textureSetup() {
        return this.textureSetup;
    }

    @Override
    public @Nullable ScreenRectangle scissorArea() {
        return this.scissorArea;
    }

    @Override
    public ScreenRectangle bounds() {
        return new ScreenRectangle(this.left, this.top, this.right - this.left, this.bottom - this.top);
    }

    //? if >=1.21.9 {
    @Override
    public void buildVertices(VertexConsumer consumer) {
        for (int i = 0; i < this.count; i++) {
            int c = i * 8;
            int t = i * 4;
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 4], this.corners[c + 5])
                    .setUv(this.uvs[t + 2], this.uvs[t + 3]).setColor(this.colours[t + 2]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 6], this.corners[c + 7])
                    .setUv(this.uvs[t + 2], this.uvs[t + 1]).setColor(this.colours[t + 3]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c], this.corners[c + 1])
                    .setUv(this.uvs[t], this.uvs[t + 1]).setColor(this.colours[t]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 2], this.corners[c + 3])
                    .setUv(this.uvs[t], this.uvs[t + 3]).setColor(this.colours[t + 1]);
        }
    }
    //?} else {
    /*@Override
    public void buildVertices(VertexConsumer consumer, float z) {
        for (int i = 0; i < this.count; i++) {
            int c = i * 8;
            int t = i * 4;
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 4], this.corners[c + 5], z)
                    .setUv(this.uvs[t + 2], this.uvs[t + 3]).setColor(this.colours[t + 2]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 6], this.corners[c + 7], z)
                    .setUv(this.uvs[t + 2], this.uvs[t + 1]).setColor(this.colours[t + 3]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c], this.corners[c + 1], z)
                    .setUv(this.uvs[t], this.uvs[t + 1]).setColor(this.colours[t]);
            consumer.addVertexWith2DPose(SCREEN, this.corners[c + 2], this.corners[c + 3], z)
                    .setUv(this.uvs[t], this.uvs[t + 3]).setColor(this.colours[t + 1]);
        }
    }
    *///?}
}
//?} else {
/*final class QuadsState {
    private QuadsState() {
    }
}
*///?}
