package dev.moon.hotwire.fabric.registration;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

public final class WorldSetMoment {
    public static final String NAME = findName();

    public static final String KEY = Type.getInternalName(Minecraft.class) + "." + NAME
            + Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(ClientLevel.class));

    private WorldSetMoment() {
    }

    private static String findName() {
        return MethodNames.find(Minecraft.class, Type.getMethodDescriptor(Type.VOID_TYPE,
                Type.getType(ClientLevel.class)), Opcodes.ACC_PRIVATE, "updateLevelInEngines");
    }
}
