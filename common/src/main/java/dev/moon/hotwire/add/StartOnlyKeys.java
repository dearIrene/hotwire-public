package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.jar.ModRoots;
import dev.moon.hotwire.jar.ZipBytes;
import dev.moon.hotwire.redefine.ClassBytes;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class StartOnlyKeys {
    private static final Set<String> GIVEN = Set.of("modmenu", "voicechat", "libjf:config", "libjf:config_naming",
            "sodium:config_api_user", "mm:early_risers");

    private static final Set<String> TOOLS = Set.of("fabric-datagen", "fabric-gametest", "fabric-client-gametest");
    private static final Set<String> START_KINDS = Set.of("main", "client", "server", "preLaunch");
    private static final Set<String> START_METHODS = Set.of("onInitialize", "onInitializeClient",
            "onInitializeServer", "onPreLaunch");
    private static final String LOADER = "net/fabricmc/loader/api/FabricLoader";
    private static final String KIWI = "kiwi";

    private StartOnlyKeys() {
    }

    static boolean mayBeStartedBy(Set<String> keys) {
        return keys.stream().anyMatch(key -> !START_KINDS.contains(key) && !GIVEN.contains(key)
                && !TOOLS.contains(key));
    }

    static @Nullable String findHost(List<ModManifest> manifests, Set<String> adding, Set<String> starts) {
        for (ModManifest manifest : manifests) {
            for (String key : manifest.entrypoints().keySet()) {
                if (starts.contains(key) || GIVEN.contains(key)) {
                    continue;
                }
                int colon = key.indexOf(':');
                String host = colon > 0 ? key.substring(0, colon) : key;
                if (!adding.contains(host) && readsOnlyAtStart(host, key)) {
                    return host;
                }
            }
        }
        return null;
    }

    static @Nullable String findKiwi(Map<String, Path> added) {
        return !added.containsKey(KIWI) && FabricLoader.getInstance().isModLoaded(KIWI)
                && added.entrySet().stream().anyMatch(mod -> hasKiwiFile(mod.getValue(), mod.getKey())) ? KIWI : null;
    }

    static boolean hasKiwiFile(Path jar, String id) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(id + ".kiwi.yaml") != null;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean readsOnlyAtStart(String host, String key) {
        ModContainer container = FabricLoader.getInstance().getModContainer(host).orElse(null);
        if (container == null || !(container.getMetadata() instanceof LoaderModMetadata metadata)) {
            return false;
        }
        for (String kind : START_KINDS) {
            for (EntrypointMetadata entry : metadata.getEntrypoints(kind)) {
                String type = entry.getValue();
                int member = type.indexOf("::");
                byte[] bytes = read(container, (member < 0 ? type : type.substring(0, member)).replace('.', '/')
                        + ".class");

                if (bytes != null && (readsAtStart(bytes, key) || RelayedStarts.findRelays(bytes, Set.of(key))
                        .stream().anyMatch(relay -> relay.code() == null))) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean readsAtStart(byte[] classBytes, String key) {
        if (!ClassBytes.mentions(classBytes, key.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        ClassNode node = ClassNodes.read(classBytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            if (!isStart(method.name)) {
                continue;
            }
            boolean named = false;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) {
                    named = text.equals(key);
                } else if (named && insn instanceof MethodInsnNode call && call.owner.equals(LOADER)
                        && call.name.startsWith("getEntrypoint")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isStart(String method) {
        for (String start : START_METHODS) {
            if (method.equals(start) || method.startsWith("lambda$" + start + "$")) {
                return true;
            }
        }
        return false;
    }

    private static byte @Nullable [] read(ModContainer container, String name) {
        for (Path root : ModRoots.of(container)) {
            Path file = root.resolve(name);
            if (!Files.isRegularFile(file)) {
                continue;
            }
            try (InputStream in = Files.newInputStream(file)) {
                return ZipBytes.readEntry(in);
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }
}
