package dev.moon.hotwire.fabric.screen;

//? if >=1.21.9 {
import com.mojang.blaze3d.platform.cursor.CursorTypes;
//?}
//? if <1.21.2 {
/*import com.mojang.blaze3d.systems.RenderSystem;
*///?}
import dev.moon.hotwire.ui.widgets.Canvas;
import dev.moon.hotwire.ui.widgets.Colors;
import dev.moon.hotwire.ui.widgets.Palette;
import dev.moon.hotwire.ui.widgets.Shapes;
import dev.moon.hotwire.ui.widgets.Starfield;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
//?} else {
/*import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
*///?}
//? if >=26.4 {
/*import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.texture.TextureHandle;
*///?} else if >=1.21.6 {
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
//?} else if >=1.21.2 {
/*import net.minecraft.client.renderer.RenderType;
*///?}
//? if >=1.21.6 {
import java.util.ArrayDeque;
import java.util.Deque;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.joml.Matrix3x2f;
//?}
//? if >=1.21.6 && <26.1 {
/*import dev.moon.hotwire.fabric.mixin.core.client.gui.GuiGraphicsAccessor;
*///?}

public final class GuiCanvas implements Canvas {
    private static final long MAKING_BUDGET_NANOS = 1_000_000;
    private static final int STRIP = 4;

    private static final int MOST_WIDTHS = 4096;
    private static final Map<String, Integer> WIDTHS = new HashMap<>();

    private static final Map<String, FormattedCharSequence> ORDERED = new HashMap<>();
    private static Language orderedFor = Language.getInstance();

    //? if >=26.1 {
    private final GuiGraphicsExtractor graphics;
    //?} else {
    /*private final GuiGraphics graphics;
    *///?}
    private final Font font;
    //? if >=1.21.6 {
    private final Deque<ScreenRectangle> clips = new ArrayDeque<>();
    //?} else {
    /*// The scales pushed so far as one: x times scale plus shift. Before 1.21.6 the scissor takes no pose, so a clip
    private float scale = 1;
    private float shiftX;
    private float shiftY;
    private float[] scales = new float[0];
    *///?}
    private long making;

    //? if >=26.1 {
    public GuiCanvas(GuiGraphicsExtractor graphics, Font font) {
    //?} else {
    /*public GuiCanvas(GuiGraphics graphics, Font font) {
    *///?}
        this.graphics = graphics;
        this.font = font;
    }

    //? if >=1.21.9 {
    @Override
    public void requestCursor(Cursor cursor) {
        this.graphics.requestCursor(switch (cursor) {
            case RESIZE_EW -> CursorTypes.RESIZE_EW;
            case RESIZE_NS -> CursorTypes.RESIZE_NS;
            case RESIZE_ALL -> CursorTypes.RESIZE_ALL;
        });
    }
    //?}

    @Override
    public void fill(int x0, int y0, int x1, int y1, int argb) {
        if (argb >>> 24 == 0) {
            return;
        }
        this.graphics.fill(x0, y0, x1, y1, argb);
    }

    @Override
    public void fillAcross(int x0, int y0, int x1, int y1, int leftArgb, int rightArgb) {
        int width = x1 - x0;
        if (width <= 0 || y1 <= y0 || ((leftArgb | rightArgb) >>> 24) == 0) {
            return;
        }
        int strips = Math.max(1, Math.min(width, (width + STRIP - 1) / STRIP));
        for (int i = 0; i < strips; i++) {
            int from = x0 + width * i / strips;
            int to = x0 + width * (i + 1) / strips;
            float t = (i + 0.5f) / strips;
            this.fill(from, y0, to, y1, Colors.mix(leftArgb, rightArgb, t));
        }
    }

    @Override
    public void drawText(String text, int x, int y, int argb) {
        this.drawText(text, x, y, argb, true);
    }

    @Override
    public void drawTextFlat(String text, int x, int y, int argb) {
        this.drawText(text, x, y, argb, false);
    }

    @SuppressWarnings("ReferenceEquality")
    private void drawText(String text, int x, int y, int argb, boolean shadow) {
        if (argb >>> 24 < 4 || text.isEmpty()) {
            return;
        }
        Language language = Language.getInstance();
        if (language != orderedFor || ORDERED.size() >= MOST_WIDTHS) {
            ORDERED.clear();
            orderedFor = language;
        }
        FormattedCharSequence ordered = ORDERED.computeIfAbsent(text,
                words -> language.getVisualOrder(FormattedText.of(words)));

        //? if >=26.1 {
        this.graphics.text(this.font, ordered, x, y, argb, shadow);
        //?} else if >=1.21.6 {
        /*this.graphics.drawString(this.font, ordered, x, y, argb, shadow);
        *///?} else {
        /*// Before 1.21.6 the game draws shadowed words a little nearer than what they are drawn on, and a page's
        if (shadow) {
            this.graphics.drawString(this.font, ordered, x + 1, y + 1,
                    (argb & 0xFF000000) | ((argb >> 2) & 0x3F3F3F), false);
        }
        this.graphics.drawString(this.font, ordered, x, y, argb, false);
        *///?}
    }

    @Override
    public int measureText(String text) {
        Integer known = WIDTHS.get(text);
        if (known != null) {
            return known;
        }
        if (WIDTHS.size() >= MOST_WIDTHS) {
            WIDTHS.clear();
        }
        int width = this.font.width(text);
        WIDTHS.put(text, width);
        return width;
    }

    @Override
    public String clip(String text, int width) {
        return this.font.plainSubstrByWidth(text, Math.max(0, width));
    }

    private static final Map<String, Identifier> ICONS = new HashMap<>();

    @Override
    public void drawIcon(String name, int x, int y, int side, int argb) {
        Identifier texture = ICONS.computeIfAbsent(name, icon -> Identifier.fromNamespaceAndPath("hotwire",
                "textures/icon/" + icon + ".png"));
        //? if >=26.4 {
        /*this.graphics.blit(GuiPipeline.TEXTURED, texture, x, y, 0, 0, side, side, side, side, argb);
        *///?} else if >=1.21.6 {
        this.graphics.blit(RenderPipelines.GUI_TEXTURED, texture, x, y, 0, 0, side, side, side, side, argb);
        //?} else if >=1.21.2 {
        /*this.graphics.blit(RenderType::guiTextured, texture, x, y, 0, 0, side, side, side, side, argb);
        *///?} else {
        /*RenderSystem.enableBlend();
        RenderSystem.setShaderColor((argb >> 16 & 0xFF) / 255f, (argb >> 8 & 0xFF) / 255f, (argb & 0xFF) / 255f,
                (argb >>> 24) / 255f);
        this.graphics.blit(texture, x, y, 0, 0, side, side, side, side);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.disableBlend();
        *///?}
    }

    //? if <1.21.6 {
    /*private static final Identifier BUTTON = Identifier.fromNamespaceAndPath("hotwire", "widget/button");
    *///?}

    //? if >=1.21.6 {
    private static final Identifier BUTTON_FILE = Identifier.fromNamespaceAndPath("hotwire",
            "textures/gui/sprites/widget/button.png");
    private static final int BUTTON_WIDE = 200;
    private static final int BUTTON_TALL = 20;
    private static final int BUTTON_EDGE = 3;
    //?}

    @Override
    public void drawButtonTexture(int x, int y, int width, int height, float alpha) {
        if (alpha <= 0 || width <= 0 || height <= 0) {
            return;
        }
        //? if >=1.21.6 {
        //? if >=26.4 {
        /*TextureHandle image = Minecraft.getInstance().getTextureManager().getTexture(BUTTON_FILE);
        TextureSetup texture = TextureSetup.singleTexture(image.textureView(), image.sampler());
        *///?} else {
        AbstractTexture image = Minecraft.getInstance().getTextureManager().getTexture(BUTTON_FILE);
        //?}
        //? if >=26.4 {
        //?} else if >=1.21.11 {
        TextureSetup texture = TextureSetup.singleTexture(image.getTextureView(), image.getSampler());
        //?} else {
        /*TextureSetup texture = TextureSetup.singleTexture(image.getTextureView());
        *///?}
        Matrix3x2f pose = new Matrix3x2f(this.graphics.pose());
        ScreenRectangle clip = this.clips.peekLast();
        var columns = Shapes.nineSlices(width, BUTTON_WIDE, BUTTON_EDGE, BUTTON_WIDE);
        for (int[] row : Shapes.nineSlices(height, BUTTON_TALL, BUTTON_EDGE, BUTTON_TALL)) {
            float top = y + row[0];
            float bottom = top + row[1];
            for (int[] column : columns) {
                float left = x + column[0];
                float right = left + column[1];
                //? if >=26.4 {
                /*this.submit(new QuadState(GuiPipeline.TEXTURED, texture, pose, left, top, right, bottom,
                *///?} else {
                this.submit(new QuadState(RenderPipelines.GUI_TEXTURED, texture, pose, left, top, right, bottom,
                //?}
                        column[2] / (float) BUTTON_WIDE, row[2] / (float) BUTTON_TALL,
                        (column[2] + column[1]) / (float) BUTTON_WIDE, (row[2] + row[1]) / (float) BUTTON_TALL,
                        this.tintAt(pose, left, top, alpha), this.tintAt(pose, left, bottom, alpha),
                        this.tintAt(pose, right, bottom, alpha), this.tintAt(pose, right, top, alpha), clip));
            }
        }
        //?} else {
        /*// shortcut: before 1.21.6 a piece of a sprite can't be tinted, so the box gets the tint at its middle
        float u = ((x + width / 2f) * this.scale + this.shiftX) / this.graphics.guiWidth();
        float v = ((y + height / 2f) * this.scale + this.shiftY) / this.graphics.guiHeight();
        int argb = Colors.fade(Palette.tintAt(u, v), alpha);
        *///?}
        //? if >=1.21.2 && <1.21.6 {
        /*this.graphics.blitSprite(RenderType::guiTextured, BUTTON, x, y, width, height, argb);
        *///?} else if <1.21.2 {
        /*RenderSystem.enableBlend();
        RenderSystem.setShaderColor((argb >> 16 & 0xFF) / 255f, (argb >> 8 & 0xFF) / 255f, (argb & 0xFF) / 255f,
                (argb >>> 24) / 255f);
        this.graphics.blitSprite(BUTTON, x, y, width, height);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.disableBlend();
        *///?}
    }

    //? if >=1.21.6 {
    @Override
    public void drawStars(int x0, int y0, int x1, int y1, float alpha) {
        Matrix3x2f pose = this.graphics.pose();
        float left = pose.m00() * x0 + pose.m20();
        float top = pose.m11() * y0 + pose.m21();
        float right = pose.m00() * x1 + pose.m20();
        float bottom = pose.m11() * y1 + pose.m21();
        float boxLeft = Math.min(left, right);
        float boxTop = Math.min(top, bottom);
        float boxRight = Math.max(left, right);
        float boxBottom = Math.max(top, bottom);
        float[][] corners = {new float[64]};
        int[][] colours = {new int[16]};
        int[] count = {0};
        Starfield.paint(boxLeft, boxTop, boxRight, boxBottom, this.getGuiScale(), alpha, (sx0, sy0, sx1, sy1, argb) -> {
            int at = count[0]++;
            if (at == colours[0].length) {
                corners[0] = Arrays.copyOf(corners[0], at * 8);
                colours[0] = Arrays.copyOf(colours[0], at * 2);
            }
            corners[0][at * 4] = sx0;
            corners[0][at * 4 + 1] = sy0;
            corners[0][at * 4 + 2] = sx1;
            corners[0][at * 4 + 3] = sy1;
            colours[0][at] = argb;
        });
        if (count[0] == 0) {
            return;
        }
        ScreenRectangle clip = this.clips.peekLast();
        int boundsLeft = (int) Math.floor(boxLeft);
        int boundsTop = (int) Math.floor(boxTop);
        ScreenRectangle box = new ScreenRectangle(boundsLeft, boundsTop, (int) Math.ceil(boxRight) - boundsLeft,
                (int) Math.ceil(boxBottom) - boundsTop);
        //? if >=26.4 {
        /*this.submit(new StarsState(GuiPipeline.DEFAULT, corners[0], colours[0], count[0], clip,
        *///?} else {
        this.submit(new StarsState(RenderPipelines.GUI, corners[0], colours[0], count[0], clip,
        //?}
                clip != null ? clip.intersection(box) : box));
    }

    private void submit(StarsState stars) {
        //? if >=26.1 {
        this.graphics.guiRenderState.addGuiElement(stars);
        //?} else {
        /*((GuiGraphicsAccessor) this.graphics).hotwire$getGuiRenderState().submitGuiElement(stars);
        *///?}
    }

    private int tintAt(Matrix3x2f pose, float x, float y, float alpha) {
        float u = (pose.m00() * x + pose.m20()) / this.graphics.guiWidth();
        float v = (pose.m11() * y + pose.m21()) / this.graphics.guiHeight();
        return Colors.fade(Palette.tintAt(u, v), alpha);
    }
    //?}

    @Override
    public boolean drawFace(UUID player, int x, int y, int side) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        PlayerInfo info = connection == null ? null : connection.getPlayerInfo(player);
        if (info == null) {
            return false;
        }
        //? if >=26.1 {
        PlayerFaceExtractor.extractRenderState(this.graphics, info.getSkin(), x, y, side);
        //?} else {
        /*PlayerFaceRenderer.draw(this.graphics, info.getSkin(), x, y, side);
        *///?}
        return true;
    }

    @Override
    public boolean drawImage(Canvas.Image image, int x, int y, int width, int height, float alpha) {
        if (alpha <= 0) {
            return false;
        }
        double scale = Minecraft.getInstance().getWindow().getGuiScale();
        long began = System.nanoTime();
        boolean mayMake = this.making < MAKING_BUDGET_NANOS;
        Identifier texture = switch (image) {
            case ModIcons.Icon icon -> icon.findTexture((int) Math.round(width * scale), scale, mayMake);
            case Picture picture -> picture.findTexture((int) Math.round(width * scale),
                    (int) Math.round(height * scale), mayMake);
            default -> null;
        };
        this.making += System.nanoTime() - began;
        if (texture == null) {
            return false;
        }
        //? if >=1.21.2 {
        int tint = (Math.round(Math.min(1, alpha) * 255) << 24) | 0xFFFFFF;
        //?}
        //? if >=26.4 {
        /*this.graphics.blit(GuiPipeline.TEXTURED, texture, x, y, 0, 0, width, height, width, height, tint);
        *///?} else if >=1.21.6 {
        this.graphics.blit(RenderPipelines.GUI_TEXTURED, texture, x, y, 0, 0, width, height, width, height, tint);
        //?} else if >=1.21.2 {
        /*this.graphics.blit(RenderType::guiTextured, texture, x, y, 0, 0, width, height, width, height, tint);
        *///?} else {
        /*RenderSystem.enableBlend();
        RenderSystem.setShaderColor(1, 1, 1, Math.min(1, alpha));
        this.graphics.blit(texture, x, y, 0, 0, width, height, width, height);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        RenderSystem.disableBlend();
        *///?}
        return true;
    }

    @Override
    public void pushClip(int x0, int y0, int x1, int y1) {
        //? if >=1.21.6 {
        //? if >=26.2 {
        ExactScissor.enable(this.graphics, x0, y0, x1, y1);
        ScreenRectangle kept = this.graphics.scissorStack.peek();
        this.clips.addLast(kept != null ? kept : ScreenRectangle.empty());
        //?} else {
        /*// kept on the screen: the game refuses a scissor reaching past it, as a list running on to the bottom would
        Matrix3x2f pose = this.graphics.pose();
        int left = (int) Math.ceil(-pose.m20() / pose.m00());
        int top = (int) Math.ceil(-pose.m21() / pose.m11());
        int right = Math.max(left, this.getRight());
        int bottom = Math.max(top, this.getBottom());
        x0 = Math.clamp(x0, left, right);
        y0 = Math.clamp(y0, top, bottom);
        x1 = Math.clamp(x1, x0, right);
        y1 = Math.clamp(y1, y0, bottom);
        this.graphics.enableScissor(x0, y0, x1, y1);
        ScreenRectangle clip = new ScreenRectangle(x0, y0, x1 - x0, y1 - y0)
                .transformAxisAligned(this.graphics.pose());
        ScreenRectangle outer = this.clips.peekLast();
        if (outer != null) {
            ScreenRectangle both = outer.intersection(clip);
            clip = both != null ? both : ScreenRectangle.empty();
        }
        this.clips.addLast(clip);
        *///?}
        //?} else {
        /*int wide = this.graphics.guiWidth();
        int tall = this.graphics.guiHeight();
        int left = Math.clamp(Math.round(x0 * this.scale + this.shiftX), 0, wide);
        int top = Math.clamp(Math.round(y0 * this.scale + this.shiftY), 0, tall);
        this.graphics.enableScissor(left, top, Math.clamp(Math.round(x1 * this.scale + this.shiftX), left, wide),
                Math.clamp(Math.round(y1 * this.scale + this.shiftY), top, tall));
        *///?}
    }

    @Override
    public void popClip() {
        this.graphics.disableScissor();
        //? if >=1.21.6 {
        this.clips.pollLast();
        //?}
    }

    //? if >=1.21.6 {
    @Override
    public void fillQuad(float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, int argb1,
            int argb2, int argb3, int argb4) {
        if (((argb1 | argb2 | argb3 | argb4) >>> 24) == 0) {
            return;
        }
        //? if >=26.4 {
        /*this.submit(new QuadState(GuiPipeline.DEFAULT, new Matrix3x2f(this.graphics.pose()), x1, y1, x2, y2, x3, y3,
        *///?} else {
        this.submit(new QuadState(RenderPipelines.GUI, new Matrix3x2f(this.graphics.pose()), x1, y1, x2, y2, x3, y3,
        //?}
                x4, y4, argb1, argb2, argb3, argb4, this.clips.peekLast()));
    }

    private void submit(QuadState quad) {
        //? if >=26.1 {
        this.graphics.guiRenderState.addGuiElement(quad);
        //?} else {
        /*((GuiGraphicsAccessor) this.graphics).hotwire$getGuiRenderState().submitGuiElement(quad);
        *///?}
    }

    @Override
    public void fill(float x0, float y0, float x1, float y1, int argb) {
        this.fillQuad(x0, y0, x0, y1, x1, y1, x1, y0, argb, argb, argb, argb);
    }

    @Override
    public void fillAcross(float x0, float y0, float x1, float y1, int leftArgb, int rightArgb) {
        this.fillQuad(x0, y0, x0, y1, x1, y1, x1, y0, leftArgb, leftArgb, rightArgb, rightArgb);
    }

    @Override
    public void pushScale(float scaleX, float scaleY, float centerX, float centerY) {
        this.graphics.pose().pushMatrix();
        this.graphics.pose().translate(centerX, centerY);
        this.graphics.pose().scale(scaleX, scaleY);
        this.graphics.pose().translate(-centerX, -centerY);
    }
    //?}

    @Override
    public void pushScale(float scale, float centerX, float centerY) {
        //? if >=1.21.6 {
        this.graphics.pose().pushMatrix();
        this.graphics.pose().translate(centerX, centerY);
        this.graphics.pose().scale(scale, scale);
        this.graphics.pose().translate(-centerX, -centerY);
        //?} else {
        /*this.graphics.pose().pushPose();
        this.graphics.pose().translate(centerX, centerY, 0);
        this.graphics.pose().scale(scale, scale, 1);
        this.graphics.pose().translate(-centerX, -centerY, 0);
        float[] pushed = Arrays.copyOf(this.scales, this.scales.length + 3);
        pushed[pushed.length - 3] = this.scale;
        pushed[pushed.length - 2] = this.shiftX;
        pushed[pushed.length - 1] = this.shiftY;
        this.scales = pushed;
        this.shiftX += this.scale * centerX * (1 - scale);
        this.shiftY += this.scale * centerY * (1 - scale);
        this.scale *= scale;
        *///?}
    }

    @Override
    public void pushTurn(float radians, float centerX, float centerY) {
        this.pushScale(1, centerX, centerY);
        //? if >=1.21.6 {
        this.graphics.pose().rotateAbout(radians, centerX, centerY);
        //?} else {
        /*this.graphics.pose().rotateAround(com.mojang.math.Axis.ZP.rotation(radians), centerX, centerY, 0);
        *///?}
    }

    @Override
    public void pushShift(float dx, float dy) {
        //? if >=1.21.6 {
        this.graphics.pose().pushMatrix();
        this.graphics.pose().translate(dx, dy);
        //?} else {
        /*this.graphics.pose().pushPose();
        this.graphics.pose().translate(dx, dy, 0);
        float[] pushed = Arrays.copyOf(this.scales, this.scales.length + 3);
        pushed[pushed.length - 3] = this.scale;
        pushed[pushed.length - 2] = this.shiftX;
        pushed[pushed.length - 1] = this.shiftY;
        this.scales = pushed;
        this.shiftX += this.scale * dx;
        this.shiftY += this.scale * dy;
        *///?}
    }

    @Override
    public void popShift() {
        this.popScale();
    }

    @Override
    public int getRight() {
        //? if >=1.21.6 {
        Matrix3x2f pose = this.graphics.pose();
        return (int) Math.floor((this.graphics.guiWidth() - pose.m20()) / pose.m00());
        //?} else {
        /*return (int) Math.floor((this.graphics.guiWidth() - this.shiftX) / this.scale);
        *///?}
    }

    @Override
    public int getBottom() {
        //? if >=1.21.6 {
        Matrix3x2f pose = this.graphics.pose();
        return (int) Math.floor((this.graphics.guiHeight() - pose.m21()) / pose.m11());
        //?} else {
        /*return (int) Math.floor((this.graphics.guiHeight() - this.shiftY) / this.scale);
        *///?}
    }

    @Override
    public float getGuiScale() {
        return (float) Minecraft.getInstance().getWindow().getGuiScale();
    }

    @Override
    public void popScale() {
        //? if >=1.21.6 {
        this.graphics.pose().popMatrix();
        //?} else {
        /*this.graphics.pose().popPose();
        if (this.scales.length >= 3) {
            this.scale = this.scales[this.scales.length - 3];
            this.shiftX = this.scales[this.scales.length - 2];
            this.shiftY = this.scales[this.scales.length - 1];
            this.scales = Arrays.copyOf(this.scales, this.scales.length - 3);
        }
        *///?}
    }
}
