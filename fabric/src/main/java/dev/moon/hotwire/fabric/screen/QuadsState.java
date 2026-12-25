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
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2f;
import org.joml.Vector2f;
import org.jspecify.annotations.Nullable;

final class QuadsState implements GuiElementRenderState {
    private static final Matrix3x2f SCREEN = new Matrix3x2f();
    private static final Vector2f AT = new Vector2f();
    private final Store store;

    private int from;
    private int count;
    private final boolean textured;
    private final TextureSetup textureSetup;
    private final @Nullable ScreenRectangle scissorArea;
    private int left = Integer.MAX_VALUE;
    private int top = Integer.MAX_VALUE;
    private int right = Integer.MIN_VALUE;
    private int bottom = Integer.MIN_VALUE;
    private @Nullable ScreenRectangle bounds;
    private boolean built;

    static final class Store {
        private static WeakReference<@Nullable Store> last = new WeakReference<>(null);

        private static int room = 1024;

        private float[] corners;
        private float[] uvs;
        private int[] colours;
        private int count;

        private int open;
        //? if >=1.21.11 {
        private static final int MOST_TEXTS = 1024;
        private final IdentityHashMap<FormattedCharSequence, LaidText> texts = new IdentityHashMap<>();
        private int laid;
        //?}

        private Store() {
            this.corners = new float[room * 8];
            this.uvs = new float[room * 4];
            this.colours = new int[room * 4];
        }

        static Store find() {
            Store store = last.get();
            if (store == null || (store.open > 0 && store.count > 3 * room)) {
                store = new Store();
                last = new WeakReference<>(store);
            } else if (store.open == 0 && store.count > 0) {
                room = store.count + store.count / 8 + 16;
                store.count = 0;
            }
            return store;
        }

        //? if >=1.21.11 {
        LaidText findText(Font font, FormattedCharSequence words, int argb, boolean shadow) {
            LaidText first = this.texts.get(words);
            LaidText text = LaidText.find(first, argb, shadow);
            if (text == null) {
                if (this.laid++ >= MOST_TEXTS) {
                    this.texts.clear();
                    this.laid = 1;
                    first = null;
                }
                text = new LaidText(font, words, argb, shadow, first);
                this.texts.put(words, text);
            }
            return text;
        }
        //?}

        private int makeRoom() {
            if (this.count * 4 == this.colours.length) {
                this.corners = Arrays.copyOf(this.corners, this.count * 16);
                this.uvs = Arrays.copyOf(this.uvs, this.count * 8);
                this.colours = Arrays.copyOf(this.colours, this.count * 8);
            }
            return this.count;
        }
    }

    QuadsState(Store store, boolean textured, TextureSetup textureSetup, @Nullable ScreenRectangle scissorArea) {
        this.store = store;
        this.textured = textured;
        this.textureSetup = textureSetup;
        this.scissorArea = scissorArea;
    }

    boolean takes(TextureSetup texture, @Nullable ScreenRectangle scissor) {
        return (this.count == 0 || this.from + this.count == this.store.count)
                && this.textureSetup.equals(texture) && Objects.equals(this.scissorArea, scissor);
    }

    boolean isEmpty() {
        return this.count == 0;
    }

    void add(Matrix3x2f pose, float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, int col1,
            int col2, int col3, int col4, float u0, float v0, float u1, float v1) {
        int at = this.store.makeRoom();
        float[] corners = this.store.corners;
        place(pose, x1, y1, corners, at * 8);
        place(pose, x2, y2, corners, at * 8 + 2);
        place(pose, x3, y3, corners, at * 8 + 4);
        place(pose, x4, y4, corners, at * 8 + 6);
        if (!this.cover(corners, at * 8)) {
            return;
        }
        int[] colours = this.store.colours;
        colours[at * 4] = col1;
        colours[at * 4 + 1] = col2;
        colours[at * 4 + 2] = col3;
        colours[at * 4 + 3] = col4;
        float[] uvs = this.store.uvs;
        uvs[at * 4] = u0;
        uvs[at * 4 + 1] = v0;
        uvs[at * 4 + 2] = u1;
        uvs[at * 4 + 3] = v1;
        if (this.count++ == 0) {
            this.from = at;
            this.store.open++;
        }
        this.store.count++;
    }

    void addOnScreen(float x0, float y0, float x1, float y1, int argb) {
        this.add(SCREEN, x0, y0, x0, y1, x1, y1, x1, y0, argb, argb, argb, argb, 0, 0, 0, 0);
    }

    private static void place(Matrix3x2f pose, float x, float y, float[] corners, int at) {
        pose.transformPosition(x, y, AT);
        corners[at] = AT.x;
        corners[at + 1] = AT.y;
    }

    private boolean cover(float[] corners, int at) {
        int boxLeft = (int) Math.floor(Math.min(Math.min(corners[at], corners[at + 2]),
                Math.min(corners[at + 4], corners[at + 6])));
        int boxTop = (int) Math.floor(Math.min(Math.min(corners[at + 1], corners[at + 3]),
                Math.min(corners[at + 5], corners[at + 7])));
        int boxRight = (int) Math.ceil(Math.max(Math.max(corners[at], corners[at + 2]),
                Math.max(corners[at + 4], corners[at + 6])));
        int boxBottom = (int) Math.ceil(Math.max(Math.max(corners[at + 1], corners[at + 3]),
                Math.max(corners[at + 5], corners[at + 7])));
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
        ScreenRectangle box = this.bounds;
        if (box == null) {
            box = new ScreenRectangle(this.left, this.top, this.right - this.left, this.bottom - this.top);
            this.bounds = box;
        }
        return box;
    }

    private void close() {
        if (!this.built) {
            this.built = true;
            this.store.open--;
        }
    }

    //? if >=1.21.9 {
    @Override
    public void buildVertices(VertexConsumer consumer) {
        float[] corners = this.store.corners;
        float[] uvs = this.store.uvs;
        int[] colours = this.store.colours;
        for (int i = this.from; i < this.from + this.count; i++) {
            int c = i * 8;
            int t = i * 4;
            consumer.addVertexWith2DPose(SCREEN, corners[c + 4], corners[c + 5])
                    .setUv(uvs[t + 2], uvs[t + 3]).setColor(colours[t + 2]);
            consumer.addVertexWith2DPose(SCREEN, corners[c + 6], corners[c + 7])
                    .setUv(uvs[t + 2], uvs[t + 1]).setColor(colours[t + 3]);
            consumer.addVertexWith2DPose(SCREEN, corners[c], corners[c + 1])
                    .setUv(uvs[t], uvs[t + 1]).setColor(colours[t]);
            consumer.addVertexWith2DPose(SCREEN, corners[c + 2], corners[c + 3])
                    .setUv(uvs[t], uvs[t + 3]).setColor(colours[t + 1]);
        }
        this.close();
    }
    //?} else {
    /*@Override
    public void buildVertices(VertexConsumer consumer, float z) {
        float[] corners = this.store.corners;
        float[] uvs = this.store.uvs;
        int[] colours = this.store.colours;
        for (int i = this.from; i < this.from + this.count; i++) {
            int c = i * 8;
            int t = i * 4;
            consumer.addVertexWith2DPose(SCREEN, corners[c + 4], corners[c + 5], z)
                    .setUv(uvs[t + 2], uvs[t + 3]).setColor(colours[t + 2]);
            consumer.addVertexWith2DPose(SCREEN, corners[c + 6], corners[c + 7], z)
                    .setUv(uvs[t + 2], uvs[t + 1]).setColor(colours[t + 3]);
            consumer.addVertexWith2DPose(SCREEN, corners[c], corners[c + 1], z)
                    .setUv(uvs[t], uvs[t + 1]).setColor(colours[t]);
            consumer.addVertexWith2DPose(SCREEN, corners[c + 2], corners[c + 3], z)
                    .setUv(uvs[t], uvs[t + 3]).setColor(colours[t + 1]);
        }
        this.close();
    }
    *///?}
}
//?} else {
/*final class QuadsState {
    private QuadsState() {
    }
}
*///?}
