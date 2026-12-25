package dev.moon.hotwire.fabric.screen;

//? if >=26.4 {
/*import net.minecraft.client.gui.GuiPipeline;
*///?} else if >=26.3 {
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
//?} else if >=1.21.11 {
/*import com.mojang.blaze3d.pipeline.RenderPipeline;
*///?}
//? if >=26.1 {
import net.minecraft.client.renderer.state.gui.GlyphRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
//?} else if >=1.21.11 {
/*import net.minecraft.client.gui.render.state.GlyphRenderState;
import net.minecraft.client.gui.render.state.GuiElementRenderState;
import net.minecraft.client.gui.render.state.GuiTextRenderState;
*///?}
//? if >=1.21.11 {
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

final class LaidText {
    private static final Matrix3x2f ORIGIN = new Matrix3x2f();
    private static final Matrix4f PLACE = new Matrix4f();
    private static final int FULL_BRIGHT = 0xF000F0;

    private static @Nullable GpuTextureView sheet;
    private final int argb;
    private final boolean shadow;

    private final @Nullable LaidText next;

    private final List<TextRenderable> letters;
    private final @Nullable ScreenRectangle box;

    LaidText(Font font, FormattedCharSequence words, int argb, boolean shadow, @Nullable LaidText next) {
        this.argb = argb;
        this.shadow = shadow;
        this.next = next;
        GuiTextRenderState laid = new GuiTextRenderState(font, words, ORIGIN, 0, 0, argb, 0, shadow, false, null);
        List<TextRenderable> all = new ArrayList<>();
        boolean[] same = {true};
        laid.ensurePrepared().visit(new Font.GlyphVisitor() {
            @Override
            public void acceptGlyph(TextRenderable.Styled letter) {
                this.take(letter);
            }

            @Override
            public void acceptEffect(TextRenderable effect) {
                this.take(effect);
            }

            @SuppressWarnings("ReferenceEquality")
            private void take(TextRenderable letter) {
                all.add(letter);
                same[0] &= letter.getClass().getName().startsWith("net.minecraft.")
                        && letter.textureView() == all.getFirst().textureView()
                        && letter.guiPipeline() == all.getFirst().guiPipeline();
            }
        });
        this.letters = same[0] ? all : List.of();
        this.box = laid.bounds();
        noteSheet(this.letters);
    }

    private static void noteSheet(List<TextRenderable> letters) {
        if (!letters.isEmpty()) {
            sheet = letters.getFirst().textureView();
        }
    }

    static boolean hasNewFonts() {
        GpuTextureView last = sheet;
        if (last == null || !last.isClosed()) {
            return false;
        }
        sheet = null;
        return true;
    }

    static @Nullable LaidText find(@Nullable LaidText first, int argb, boolean shadow) {
        for (LaidText laid = first; laid != null; laid = laid.next) {
            if (laid.argb == argb && laid.shadow == shadow) {
                return laid.letters.isEmpty() || !laid.letters.getFirst().textureView().isClosed() ? laid : null;
            }
        }
        return null;
    }

    @Nullable Placed place(Matrix3x2f pose, int x, int y, @Nullable ScreenRectangle clip) {
        ScreenRectangle box = this.box;
        if (this.letters.isEmpty() || box == null) {
            return null;
        }
        ScreenRectangle bounds = new ScreenRectangle(box.left() + x, box.top() + y, box.width(), box.height())
                .transformMaxBounds(pose);
        return new Placed(this.letters, new Matrix3x2f(pose).translate(x, y), clip,
                clip == null ? bounds : clip.intersection(bounds));
    }

    static final class Placed implements GuiElementRenderState {
        private final List<TextRenderable> letters;
        private final Matrix3x2f pose;
        private final @Nullable ScreenRectangle scissorArea;
        private final @Nullable ScreenRectangle bounds;
        private @Nullable TextureSetup textureSetup;

        Placed(List<TextRenderable> letters, Matrix3x2f pose, @Nullable ScreenRectangle scissorArea,
                @Nullable ScreenRectangle bounds) {
            this.letters = letters;
            this.pose = pose;
            this.scissorArea = scissorArea;
            this.bounds = bounds;
        }

        @Override
        //? if >=26.4 {
        /*public GuiPipeline pipeline() {
        *///?} else {
        public RenderPipeline pipeline() {
        //?}
            return this.letters.getFirst().guiPipeline();
        }

        @Override
        public TextureSetup textureSetup() {
            TextureSetup setup = this.textureSetup;
            if (setup == null) {
                setup = new GlyphRenderState(this.pose, this.letters.getFirst(), this.scissorArea).textureSetup();
                this.textureSetup = setup;
            }
            return setup;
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
        public void buildVertices(VertexConsumer consumer) {
            PLACE.identity().mul(this.pose);
            for (TextRenderable letter : this.letters) {
                letter.render(PLACE, consumer, FULL_BRIGHT, true);
            }
        }
    }
}
//?} else {
/*final class LaidText {
    private LaidText() {
    }
}
*///?}
