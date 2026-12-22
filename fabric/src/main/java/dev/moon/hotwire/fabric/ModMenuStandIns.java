package dev.moon.hotwire.fabric;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

final class ModMenuStandIns {
    private static final String PACKAGE = "com/terraformersmc/modmenu/api/";

    private ModMenuStandIns() {
    }

    static Map<String, byte[]> read() throws IOException {
        SimpleRemapper names = new SimpleRemapper(Map.of(
                "net/minecraft/client/gui/screens/Screen", Type.getInternalName(Screen.class),
                "net/minecraft/network/chat/Component", Type.getInternalName(Component.class)));
        Map<String, byte[]> classes = new HashMap<>();
        for (String name : List.of("ModMenuApi", "ConfigScreenFactory", "UpdateChecker", "UpdateInfo",
                "UpdateChannel")) {
            try (InputStream in = ModMenuStandIns.class.getResourceAsStream("/hotwire-modmenu/" + name + ".bin")) {
                if (in == null) {
                    throw new IOException("Hotwire's jar has no " + name + ".bin");
                }
                ClassWriter out = new ClassWriter(0);
                new ClassReader(in.readAllBytes()).accept(new ClassRemapper(out, names), 0);
                classes.put(PACKAGE + name, out.toByteArray());
            }
        }
        return classes;
    }
}
