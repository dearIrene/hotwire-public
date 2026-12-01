package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.version.DrawingDevice;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.stb.STBImage;

public final class PixelState {
    private static final int[][] DEFAULTS = {
            {GL11C.GL_UNPACK_SWAP_BYTES, 0}, {GL11C.GL_UNPACK_LSB_FIRST, 0}, {GL11C.GL_UNPACK_ROW_LENGTH, 0},
            {GL11C.GL_UNPACK_SKIP_ROWS, 0}, {GL11C.GL_UNPACK_SKIP_PIXELS, 0}, {GL11C.GL_UNPACK_ALIGNMENT, 4},
            {0x806E, 0}, {0x806D, 0},
            {GL11C.GL_PACK_SWAP_BYTES, 0}, {GL11C.GL_PACK_LSB_FIRST, 0}, {GL11C.GL_PACK_ROW_LENGTH, 0},
            {GL11C.GL_PACK_SKIP_ROWS, 0}, {GL11C.GL_PACK_SKIP_PIXELS, 0}, {GL11C.GL_PACK_ALIGNMENT, 4}};

    private static final int[][] BUFFERS = {{0x88EC, 0x88EF}, {0x88EB, 0x88ED}};

    private PixelState() {
    }

    private static boolean hasContext() {
        if (DrawingDevice.isVulkan()) {
            return false;
        }
        try {
            GL.getCapabilities();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    public static void runAsAtStart(Runnable work) {
        if (!hasContext()) {
            try {
                work.run();
            } finally {
                STBImage.stbi_set_flip_vertically_on_load(false);
            }
            return;
        }
        int[] had = new int[DEFAULTS.length];
        int[] bound = new int[BUFFERS.length];
        for (int at = 0; at < DEFAULTS.length; at++) {
            had[at] = GL11C.glGetInteger(DEFAULTS[at][0]);
            GL11C.glPixelStorei(DEFAULTS[at][0], DEFAULTS[at][1]);
        }
        for (int at = 0; at < BUFFERS.length; at++) {
            bound[at] = GL11C.glGetInteger(BUFFERS[at][1]);
            GL15C.glBindBuffer(BUFFERS[at][0], 0);
        }
        try {
            work.run();
        } finally {
            STBImage.stbi_set_flip_vertically_on_load(false);
            for (int at = 0; at < DEFAULTS.length; at++) {
                GL11C.glPixelStorei(DEFAULTS[at][0], had[at]);
            }
            for (int at = 0; at < BUFFERS.length; at++) {
                GL15C.glBindBuffer(BUFFERS[at][0], bound[at]);
            }
        }
    }
}
