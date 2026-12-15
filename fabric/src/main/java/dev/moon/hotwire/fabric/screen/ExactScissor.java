package dev.moon.hotwire.fabric.screen;

//? if >=26.2 {
import java.util.Arrays;
import java.util.IdentityHashMap;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.joml.Matrix3x2fc;
import org.joml.Vector2f;
import org.jspecify.annotations.Nullable;
//?}

public final class ExactScissor {
    //? if >=26.2 {
    private static final IdentityHashMap<ScreenRectangle, float[]> EXACT = new IdentityHashMap<>();

    private static final int MOST = 4096;

    private static float @Nullable [] pending;
    //?}

    private ExactScissor() {
    }

    //? if >=26.2 {
    public static void enable(GuiGraphicsExtractor graphics, float x1, float y1, float x2, float y2) {
        if (EXACT.size() > MOST) {
            EXACT.clear();
        }
        Matrix3x2fc pose = graphics.pose();
        Vector2f a = pose.transformPosition(x1, y1, new Vector2f());
        Vector2f b = pose.transformPosition(x2, y2, new Vector2f());

        float wide = graphics.guiWidth();
        float tall = graphics.guiHeight();
        float left = Math.clamp(Math.min(a.x, b.x), 0, wide);
        float top = Math.clamp(Math.min(a.y, b.y), 0, tall);
        float right = Math.clamp(Math.max(a.x, b.x), left, wide);
        float bottom = Math.clamp(Math.max(a.y, b.y), top, tall);
        int wholeLeft = (int) Math.floor(left);
        int wholeTop = (int) Math.floor(top);
        pending = new float[] {left, top, right, bottom};
        try {
            graphics.scissorStack.push(new ScreenRectangle(wholeLeft, wholeTop,
                    (int) Math.ceil(right) - wholeLeft, (int) Math.ceil(bottom) - wholeTop));
        } finally {
            pending = null;
        }
    }

    public static boolean isIdle() {
        return pending == null && EXACT.isEmpty();
    }

    public static float @Nullable [] pending() {
        return pending;
    }

    public static float @Nullable [] exact(@Nullable ScreenRectangle rectangle) {
        return rectangle == null ? null : EXACT.get(rectangle);
    }

    private static float[] edges(ScreenRectangle rectangle) {
        float[] exact = EXACT.get(rectangle);
        return exact != null ? exact : new float[] {rectangle.left(), rectangle.top(), rectangle.right(),
                rectangle.bottom()};
    }

    public static void remember(ScreenRectangle kept, float[] pushed, ScreenRectangle parent) {
        float[] outer = edges(parent);
        float left = Math.max(pushed[0], outer[0]);
        float top = Math.max(pushed[1], outer[1]);
        float right = Math.min(pushed[2], outer[2]);
        float bottom = Math.min(pushed[3], outer[3]);
        EXACT.put(kept, new float[] {left, top, Math.max(left, right), Math.max(top, bottom)});
    }

    public static void rememberInside(ScreenRectangle kept, ScreenRectangle pushed, ScreenRectangle parent) {
        if (EXACT.containsKey(parent)) {
            remember(kept, edges(pushed), parent);
        }
    }

    public static boolean isSame(@Nullable ScreenRectangle a, @Nullable ScreenRectangle b) {
        return Arrays.equals(exact(a), exact(b));
    }

    public static void endFrame() {
        EXACT.clear();
    }
    //?}
}
