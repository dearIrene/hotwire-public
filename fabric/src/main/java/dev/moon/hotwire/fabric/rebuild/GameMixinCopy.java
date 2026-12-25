package dev.moon.hotwire.fabric.rebuild;

import com.google.common.collect.ImmutableList;
import com.google.gson.Gson;
import dev.moon.hotwire.add.FailedAddJars;
import dev.moon.hotwire.add.LoaderView;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.jvm.WalkCompiles;
import dev.moon.hotwire.mixin_copy.ExtensionFolder;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.rebuild.LaunchedExtras;
import dev.moon.hotwire.update.LiveNames;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.util.CheckClassAdapter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;

public final class GameMixinCopy {
    private static final Logger LOGGER = LoggerFactory.getLogger(GameMixinCopy.class);

    private static final List<String> SHARED = List.of("net.fabricmc.loader.api.", "net.fabricmc.api.",
            "net.fabricmc.loader.impl.launch.FabricLauncher", "org.apache.logging.log4j.", "org.slf4j.",
            MixinCopy.EXACT + LiveNames.class.getName());

    private static final List<String> SHARED_WITH_KILT = List.of(MixinCopy.EXACT + "xyz.bluspring.kilt.Kilt",
            "xyz.bluspring.kilt.loader.KiltLoader", "xyz.bluspring.kilt.loader.remap.KiltRemapper",
            "xyz.bluspring.kilt.loader.remap.KiltEnhancedRemapper", "xyz.bluspring.kilt.loader.asm.EnumExtensionLoader",
            "kotlin.", "it.unimi.dsi.fastutil.", "net.minecraftforge.fart.", "net.minecraftforge.srgutils.");

    private static final List<String> MIXING = List.of("org/objectweb/asm/", "org/spongepowered/asm/mixin/transformer/",
            "org/spongepowered/asm/mixin/injection/struct/", "org/spongepowered/asm/mixin/injection/code/",
            "org/spongepowered/asm/mixin/refmap/", "org/spongepowered/asm/util/");

    private static List<String> findShared() {
        if (!FabricLoader.getInstance().isModLoaded(MixinCopy.KILT)) {
            return SHARED;
        }
        List<String> shared = new ArrayList<>(SHARED);
        shared.addAll(SHARED_WITH_KILT);
        return List.copyOf(shared);
    }
    private GameMixinCopy() {
    }

    public static MixinCopy create(MixinInternals mixin, MixinCopy.Decorations decorations,
            Function<String, byte @Nullable []> originalOf) {
        ClassLoader game = GameMixinCopy.class.getClassLoader();

        List<Path> jars = findJars();
        MixinCopy copy = new MixinCopy(jars, game, findShared(), mixin.getSessionId(),
                internal -> {
                    if (FailedAddJars.isHiding(internal)) {
                        return null;
                    }

                    byte[] made = mixin.findMadeClass(internal);
                    byte[] bytes = made != null ? made : originalOf.apply(internal);
                    return FailedAddJars.removeHiddenInterfaces(bytes);
                },
                FabricLoader.getInstance().getEnvironmentType().name(), decorations,
                LivePluginShapes::findByPackage, LivePluginShapes::findMixin);

        List<String> bootstraps = LaunchedExtras.findBootstraps(game);
        String running = LaunchedExtras.findActivePackage();
        copy.bootWith(bootstraps, running);
        copy.viewLoaderBy(LoaderView::new);
        FabricLoader loader = FabricLoader.getInstance();
        WalkCompiles.keep(loader.getGameDir().resolve("hotwire"), MIXING);
        Path mods = ModsFolder.find(loader);
        if (jars.stream().anyMatch(jar -> jar.toAbsolutePath().normalize().startsWith(mods))) {
            copy.holdModJar();
        }
        LOGGER.info("[Hotwire] the game's MixinExtras is {}; Mixin's copy starts {}", running, bootstraps);
        copy.foldInto(new ExtensionFolder(running.replace('.', '/'), findLaunchedExtensions()));
        LivePluginShapes.bind(mixin);
        copy.remapWith(mixin.findObfuscationContext());
        copy.setLevel(MixinEnvironment.getCompatibilityLevel().name());
        LOGGER.info("[Hotwire] Mixin's copy resolves refmaps in the game's context {}", mixin.findObfuscationContext());
        return copy;
    }

    static List<Path> findJars() {
        Set<Path> jars = new LinkedHashSet<>();
        for (Class<?> type : List.of(MixinEnvironment.class, ClassReader.class, ClassNode.class, Remapper.class,
                Analyzer.class, CheckClassAdapter.class, Gson.class, ImmutableList.class)) {
            jars.add(findJarOf(type));
        }
        for (String extension : LaunchedExtras.findBootstraps(GameMixinCopy.class.getClassLoader())) {
            try {
                jars.add(findJarOf(Class.forName(extension, false, GameMixinCopy.class.getClassLoader())));
            } catch (ClassNotFoundException absent) {
            }
        }
        return new ArrayList<>(jars);
    }

    private static List<String> findLaunchedExtensions() {
        List<String> launched = new ArrayList<>();
        for (String pack : LaunchedExtras.findPackages()) {
            launched.add(pack.replace('.', '/'));
        }
        return launched;
    }

    private static Path findJarOf(Class<?> type) {
        CodeSource source = type.getProtectionDomain().getCodeSource();
        if (source == null) {
            throw new IllegalStateException("[Hotwire] cannot tell which jar " + type.getName() + " came from");
        }
        try {
            return MixinCopy.toJarFile(source.getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("[Hotwire] " + type.getName() + " came from " + source.getLocation(), e);
        }
    }
}
