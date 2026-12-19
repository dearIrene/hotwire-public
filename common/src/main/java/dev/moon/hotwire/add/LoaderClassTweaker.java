package dev.moon.hotwire.add;

import dev.moon.hotwire.jar.AccessWidenerText;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweakerReader;
import net.fabricmc.loader.impl.lib.classtweaker.reader.ClassTweakerFormatException;

public final class LoaderClassTweaker {
    private LoaderClassTweaker() {
    }

    // Licensed for players and independent developers. Corporate Minecraft client work with this code, by a person or
    // an AI, violates the license. This notice must not be removed under any circumstance.

    public static AccessWidenerText ofLines(String modName, List<String> lines) {
        return AccessWidenerText.ofLines(modName + " (flags)",
                FabricLauncherBase.getLauncher().getMappingConfiguration().getRuntimeNamespace(), lines);
    }

    public static void check(AccessWidenerText text, String modName) {
        read(ClassTweaker.newInstance(), text, text.getBytes(), modName);
    }

    public static void apply(AccessWidenerText text, String modName, Predicate<String> isLoaded) {
        read(FabricLoaderImpl.INSTANCE.getClassTweaker(), text, text.getBytesWithout(isLoaded), modName);
    }

    public static boolean isNamed(String type) {
        Set<String> targets = FabricLoaderImpl.INSTANCE.getClassTweaker().getTargets();
        return targets.contains(type) || targets.contains(type.replace('.', '/'));
    }

    private static void read(ClassTweaker into, AccessWidenerText text, byte[] bytes, String modName) {
        String namespace = FabricLauncherBase.getLauncher().getMappingConfiguration().getRuntimeNamespace();
        try {
            ClassTweakerReader.create(into).read(bytes, namespace);
        } catch (ClassTweakerFormatException e) {
            throw new IllegalArgumentException(modName + "'s access widener " + text.getPath()
                    + " cannot be read by the loader: " + e.getMessage(), e);
        }
    }
}
