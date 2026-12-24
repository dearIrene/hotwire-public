package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.redefine.StartArguments;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
//? if >=26.2 {
import net.minecraft.client.renderer.extract.LevelExtractor;
//?}
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

public final class WorldSetMoment {
    private static final String DESC = Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(ClientLevel.class));
    public static final String NAME = findName();

    private static final String KEY = Type.getInternalName(Minecraft.class) + "." + NAME + DESC;

    private static final Map<String, String> HANDED_ON = findHandedOn();

    private WorldSetMoment() {
    }

    public static void save(ClientLevel level) {
        StartArguments.save(KEY, level);
        HANDED_ON.forEach((owner, name) -> StartArguments.save(owner + "." + name + DESC, level));
    }

    public static void forget() {
        StartArguments.forget(KEY);
        HANDED_ON.forEach((owner, name) -> StartArguments.forget(owner + "." + name + DESC));
    }

    public static Set<String> getHandedOn(String owner) {
        String name = HANDED_ON.get(owner);
        return name == null ? Set.of() : Set.of(name);
    }

    private static Map<String, String> findHandedOn() {
        Map<String, String> found = new LinkedHashMap<>();
        for (Class<?> owner : List.of(LevelRenderer.class, GameRenderer.class, ParticleEngine.class
                //? if >=26.2 {
                , LevelExtractor.class
                //?}
                )) {
            found.put(Type.getInternalName(owner), MethodNames.find(owner, DESC, 0, "setLevel"));
        }
        return found;
    }

    private static String findName() {
        return MethodNames.find(Minecraft.class, DESC, Opcodes.ACC_PRIVATE, "updateLevelInEngines");
    }
}
