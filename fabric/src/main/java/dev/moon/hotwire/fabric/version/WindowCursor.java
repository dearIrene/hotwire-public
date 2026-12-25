package dev.moon.hotwire.fabric.version;

import java.util.Set;
//? if >=1.21.9 {
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import net.minecraft.client.Minecraft;
//?}

public final class WindowCursor {
    private WindowCursor() {
    }

    public static void chooseAgainFor(Set<String> patched) {
        //? if >=1.21.9 {
        if (patched.stream().noneMatch(name -> name.startsWith("com/mojang/blaze3d/platform/Window")
                || name.startsWith("com/mojang/blaze3d/platform/cursor/"))) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        game.execute(() -> {
            Window window = game.getWindow();
            for (FieldSlots.Slot field : Fields.getDeclared(Window.class)) {
                try {
                    if (!field.isStatic() && field.getType() == CursorType.class) {
                        field.set(window, CursorTypes.CROSSHAIR);
                    }
                } catch (IllegalAccessException | RuntimeException e) {
                }
            }
            window.selectCursor(CursorType.DEFAULT);
        });
        //?}
    }
}
