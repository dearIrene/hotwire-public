package dev.moon.hotwire.rebuild;

import dev.moon.hotwire.jar.ZipBytes;
import dev.moon.hotwire.jvm.ClassPathIndex;
import dev.moon.hotwire.redefine.ClassBytes;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.GameProvider;
import net.fabricmc.loader.impl.game.patch.GameTransformer;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.transformer.FabricTransformer;
import org.jspecify.annotations.Nullable;

public final class PreMixinReads {
    private static final byte[] ENVIRONMENT = "net/fabricmc/api/Environment".getBytes(StandardCharsets.ISO_8859_1);
    private final GameTransformer patches;
    private final boolean development;
    private final EnvType environment;
    private final ClassLoader gameLoader;

    private volatile @Nullable Set<String> patchedNames;

    private PreMixinReads(GameTransformer patches, boolean development, EnvType environment,
            ClassLoader gameLoader) {
        this.patches = patches;
        this.development = development;
        this.environment = environment;
        this.gameLoader = gameLoader;
    }

    static @Nullable PreMixinReads bind() {
        try {
            FabricLauncher launcher = FabricLauncherBase.getLauncher();
            return new PreMixinReads(FabricLoaderImpl.INSTANCE.getGameProvider().getEntrypointTransformer(),
                    launcher.isDevelopment(), launcher.getEnvironmentType(), launcher.getTargetClassLoader());
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    byte @Nullable [] read(String internal, Class<?> loaded) {
        String name = internal.replace('/', '.');
        if (name.startsWith("org.apache.logging.log4j")) {
            return null;
        }
        URL from = findFile(loaded);
        if (from == null) {
            return null;
        }
        try {
            byte[] input = this.patches.transform(name);
            if (input == null) {
                input = this.readWhole(internal, loaded, from);
            }
            return isUntouched(name, input) ? input
                    : FabricTransformer.transform(this.development, this.environment, name, input);
        } catch (IOException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static boolean isUntouched(String name, byte[] input) {
        if (ClassBytes.mentions(input, ENVIRONMENT)) {
            return false;
        }
        try {
            Set<GameProvider.BuiltinTransform> builtin = FabricLoaderImpl.INSTANCE.getGameProvider()
                    .getBuiltinTransforms(name);
            if (builtin.contains(GameProvider.BuiltinTransform.WIDEN_ALL_PACKAGE_ACCESS)
                    && FabricLauncherBase.getLauncher().getMappingConfiguration().requiresPackageAccessHack()) {
                return false;
            }
            return !builtin.contains(GameProvider.BuiltinTransform.CLASS_TWEAKS)
                    || !FabricLoaderImpl.INSTANCE.getClassTweaker().getTargets().contains(name.replace('.', '/'));
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    byte @Nullable [] readSamePool(String internal, Class<?> loaded) {
        if (!this.isReadAsFiled(internal)) {
            return null;
        }
        URL from = findFile(loaded);
        if (from == null) {
            return null;
        }
        try {
            return this.readWhole(internal, loaded, from);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    boolean isReadAsFiled(String internal) {
        try {
            return !this.isPatched(internal)
                    && !FabricLoaderImpl.INSTANCE.getClassTweaker().getTargets().contains(internal);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private boolean isPatched(String internal) {
        Set<String> names = this.patchedNames;
        if (names == null) {
            names = PatchedNames.read(this.patches);
            if (names == null) {
                return this.patches.transform(internal.replace('/', '.')) != null;
            }
            this.patchedNames = names;
        }
        return names.contains(internal);
    }

    private static final class PatchedNames {
        private static final @Nullable Field LOCATED = find("entrypointsLocated");
        private static final @Nullable Field CLASSES = find("patchedClasses");

        private PatchedNames() {
        }

        private static @Nullable Field find(String name) {
            try {
                Field field = GameTransformer.class.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }

        @SuppressWarnings("unchecked")
        static @Nullable Set<String> read(GameTransformer patches) {
            Field located = LOCATED;
            Field classes = CLASSES;
            if (located == null || classes == null) {
                return null;
            }
            try {
                if (!located.getBoolean(patches)) {
                    return null;
                }
                Set<String> names = new HashSet<>();
                for (String name : ((Map<String, byte[]>) classes.get(patches)).keySet()) {
                    names.add(name.replace('.', '/'));
                }
                return Set.copyOf(names);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
    }

    public static byte @Nullable [] readFile(String internal, Class<?> loaded) {
        if (findFile(loaded) == null) {
            return null;
        }
        try {
            return readThroughLoader(internal, loaded);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private byte[] readWhole(String internal, Class<?> loaded, URL from) throws IOException {
        if (loaded.getClassLoader() == this.gameLoader) {
            try {
                byte[] indexed = ClassPathIndex.read(internal + ".class", Path.of(from.toURI()));
                if (indexed != null) {
                    return indexed;
                }
            } catch (URISyntaxException | RuntimeException e) {
            }
        }
        return readThroughLoader(internal, loaded);
    }

    private static byte[] readThroughLoader(String internal, Class<?> loaded) throws IOException {
        try (InputStream in = loaded.getClassLoader().getResourceAsStream(internal + ".class")) {
            if (in == null) {
                throw new IOException(internal + " has no class file");
            }

            return ZipBytes.readEntry(in, in.available());
        }
    }

    private static @Nullable URL findFile(Class<?> loaded) {
        CodeSource source = loaded.getProtectionDomain().getCodeSource();
        URL location = source == null ? null : source.getLocation();
        return location != null && "file".equals(location.getProtocol()) ? location : null;
    }
}
