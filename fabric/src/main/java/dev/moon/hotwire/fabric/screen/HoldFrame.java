package dev.moon.hotwire.fabric.screen;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
//? if >=26.3 {
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuSurface;
import dev.moon.hotwire.fabric.ModViews;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.systems.CommandEncoderAccessor;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.jspecify.annotations.Nullable;
//?} else if >=26.2 {
/*import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.moon.hotwire.fabric.ModViews;
import dev.moon.hotwire.fabric.mixin.core.blaze3d.systems.CommandEncoderAccessor;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.jspecify.annotations.Nullable;
*///?} else if <1.21.2 {
/*import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.moon.hotwire.fabric.ModViews;
import net.minecraft.client.gui.GuiGraphics;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.glfw.GLFW;
*///?}

public final class HoldFrame {
    private static final Logger LOGGER = LoggerFactory.getLogger(HoldFrame.class);
    private static final long EVERY_NANOS = 16_000_000L;
    private static final long SLOW_DRAW_NANOS = 250_000_000L;
    private static long drawnAt;

    private static volatile boolean failed;

    private static volatile boolean changed;

    private static volatile long stoppedAt;

    private static final ReentrantLock DRAWING = new ReentrantLock();

    private static final long STOP_WAIT_MILLIS = 8_000L;
    private static final long SLOW_STOP_MILLIS = 1_000L;
    //? if >=26.2 {
    private static @Nullable Boolean vulkan;
    //?}

    private HoldFrame() {
    }

    public static void begin() {
        failed = changed;
        drawnAt = System.nanoTime();
        //? if >=26.2 {
        freeFailed = false;
        //?}
        if (LOGGER.isDebugEnabled()) {
            String at = StackWalker.getInstance().walk(frames -> frames
                    .filter(frame -> !frame.getClassName().startsWith("dev.moon.hotwire.")).limit(8)
                    .map(frame -> frame.getClassName() + "." + frame.getMethodName())
                    .reduce("", (all, one) -> all.isEmpty() ? one : all + " < " + one));
            LOGGER.debug("[Hotwire] the hold took the game's thread at {}", at);
        }
    }

    public static boolean stopForHold() {
        changed = true;
        failed = true;
        if (stoppedAt == 0) {
            stoppedAt = System.nanoTime();
        }
        long began = System.nanoTime();
        try {
            if (!DRAWING.tryLock(STOP_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                LOGGER.warn("[Hotwire] the held frame was still being drawn {} ms after the switch asked it to stop",
                        STOP_WAIT_MILLIS);
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        DRAWING.unlock();
        long waited = (System.nanoTime() - began) / 1_000_000;
        if (waited >= SLOW_STOP_MILLIS) {
            LOGGER.info("[Hotwire] the switch waited {} ms for the held frame being drawn to finish", waited);
        }
        return true;
    }

    public static void onGameTick() {
        if (changed) {
            changed = false;
            long since = stoppedAt;
            stoppedAt = 0;
            if (since != 0) {
                LOGGER.info("[Hotwire] the screen was drawn again {} ms after a switch's classes began to change",
                        (System.nanoTime() - since) / 1_000_000);
            }
        }
    }

    public static void drawIfDue() {
        if (failed || System.nanoTime() - drawnAt < EVERY_NANOS || !Minecraft.getInstance().isSameThread()) {
            return;
        }
        if (!DRAWING.tryLock()) {
            return;
        }
        drawnAt = System.nanoTime();
        try {
            if (failed) {
                return;
            }
            draw();
            long took = System.nanoTime() - drawnAt;

            if (took > SLOW_DRAW_NANOS) {
                failed = true;
                LOGGER.info("[Hotwire] the screen is not drawn for the rest of this hold: a frame took {} ms",
                        took / 1_000_000);
            }
        } catch (Exception | LinkageError e) {
            failed = true;
            LOGGER.info("[Hotwire] the screen is not drawn while the game is held", e);
        } finally {
            DRAWING.unlock();
        }
    }

    public static void freeIfDue() {
        //? if >=26.2 {
        if (!freeFailed && System.nanoTime() - freedAt >= EVERY_NANOS && Minecraft.getInstance().isSameThread()) {
            free(1);
        }
        //?}
    }

    public static void freeAll() {
        //? if >=26.2 {
        free(FREED_AFTER);
        //?}
    }

    //? if >=26.2 {
    private static final int FREED_AFTER = 3;
    private static long freedAt;

    private static boolean freeFailed;

    private static void free(int submits) {
        if (!isVulkan() || Minecraft.getInstance().windowSurface().isAcquired()) {
            return;
        }
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        if (encoder instanceof CommandEncoderAccessor open && open.hotwire$isInRenderPass()) {
            return;
        }
        try {
            for (int i = 0; i < submits; i++) {
                encoder.submit();
            }
        } catch (RuntimeException | LinkageError e) {
            freeFailed = true;
            LOGGER.info("[Hotwire] the card's memory is not freed for the rest of this hold", e);
        }
        freedAt = System.nanoTime();
    }

    private static void draw() throws Exception {
        if (!(ModViews.openScreen() instanceof RootScreen screen) || isVulkan()) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        GuiRenderer gui = (GuiRenderer) find(GameRenderer.class, GuiRenderer.class).get(game.gameRenderer);
        GuiRenderState state = (GuiRenderState) find(GuiRenderer.class, GuiRenderState.class).get(gui);
        state.reset();
        screen.drawInHold(new GuiGraphicsExtractor(game, state, -1, -1));
        gui.render();
        gui.endFrame();

        GpuSurface surface = game.windowSurface();
        if (!surface.isAcquired()) {
            surface.acquireNextTexture();
        }
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        surface.blitFromTexture(encoder, Objects.requireNonNull(game.gameRenderer.mainRenderTarget()
                .getColorTextureView()));
        encoder.submit();
        surface.present();
    }

    private static boolean isVulkan() {
        Boolean known = vulkan;
        if (known == null) {
            known = RenderSystem.getDevice().getDeviceInfo().backendName().toLowerCase(Locale.ROOT).contains("vulkan");
            vulkan = known;
        }
        return known;
    }

    private static Field find(Class<?> holder, Class<?> type) throws NoSuchFieldException {
        for (Field field : holder.getDeclaredFields()) {
            if (field.getType() == type) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException(holder.getName() + " has no " + type.getName());
    }
    //?} else if <1.21.2 {
    /*private static void draw() {
        if (!(ModViews.openScreen() instanceof RootScreen screen)) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        Window window = game.getWindow();
        RenderTarget target = game.getMainRenderTarget();
        RenderSystem.clear(16640, Minecraft.ON_OSX);
        target.bindWrite(true);
        RenderSystem.clear(256, Minecraft.ON_OSX);
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0.0F,
                (float) (window.getWidth() / window.getGuiScale()),
                (float) (window.getHeight() / window.getGuiScale()), 0.0F, 1000.0F, 21000.0F),
                        VertexSorting.ORTHOGRAPHIC_Z);
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.translation(0.0F, 0.0F, -11000.0F);
        RenderSystem.applyModelViewMatrix();
        GuiGraphics graphics = new GuiGraphics(game, game.renderBuffers().bufferSource());
        screen.drawInHold(graphics);
        graphics.flush();
        view.popMatrix();
        RenderSystem.applyModelViewMatrix();
        target.unbindWrite();
        target.blitToScreen(window.getWidth(), window.getHeight());
        GLFW.glfwSwapBuffers(window.getWindow());
    }
    *///?} else {
    /*private static void draw() {
    }
    *///?}
}
