package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.redefine.StartArguments;
import dev.moon.hotwire.redefine.StaticCalls;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.LoggerFactory;

public final class WorldSetMoment {
    private static final String DESC = Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(ClientLevel.class));
    public static final String NAME = findName();

    private static final String KEY = Type.getInternalName(Minecraft.class) + "." + NAME + DESC;

    private static final Map<String, Set<String>> HANDED_ON = findHandedOn();

    private WorldSetMoment() {
    }

    public static void save(ClientLevel level) {
        StartArguments.save(KEY, level);
        HANDED_ON.forEach((owner, names) -> names.forEach(name -> StartArguments.save(owner + "." + name + DESC,
                level)));
    }

    public static void forget() {
        StartArguments.forget(KEY);
        HANDED_ON.forEach((owner, names) -> names.forEach(name -> StartArguments.forget(owner + "." + name + DESC)));
    }

    public static Set<String> getHandedOn(String owner) {
        return HANDED_ON.getOrDefault(owner, Set.of());
    }

    private static Map<String, Set<String>> findHandedOn() {
        Map<String, Set<String>> found = Map.of();
        try (InputStream file = Minecraft.class.getResourceAsStream(
                "/" + Minecraft.class.getName().replace('.', '/') + ".class")) {
            found = file == null ? found : StaticCalls.findGiven(file.readAllBytes(), DESC);
        } catch (IOException e) {
            LoggerFactory.getLogger(WorldSetMoment.class).debug("[Hotwire] the game's class could not be read", e);
        }
        if (found.isEmpty()) {
            LoggerFactory.getLogger(WorldSetMoment.class).warn("[Hotwire] nothing is known to take the world as it is"
                    + " set: a mod turned on in a world misses what its hooks there make");
        }
        return found;
    }

    private static String findName() {
        return MethodNames.find(Minecraft.class, DESC, Opcodes.ACC_PRIVATE, "updateLevelInEngines");
    }
}
