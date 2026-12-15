package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class RelayedStarts {
    private static final Logger LOGGER = LoggerFactory.getLogger(RelayedStarts.class);
    private static final Set<String> STARTS = Set.of("main", "client", "server");
    private static final String RELAY = "invokeEntrypoints";
    private static final String RELAY_DESCRIPTOR = "(Ljava/lang/String;Ljava/lang/Class;Ljava/util/function/Consumer;)V";

    private RelayedStarts() {
    }

    record Relay(String key, String type, @Nullable Handle code) {
    }

    public static List<Runnable> collect(List<String> ids, String phase) {
        FabricLoader loader = FabricLoader.getInstance();
        Set<String> keys = new LinkedHashSet<>();
        Set<String> hosts = new LinkedHashSet<>();
        for (String id : ids) {
            ModContainer mod = loader.getModContainer(id).orElse(null);
            if (mod == null || !(mod.getMetadata() instanceof LoaderModMetadata metadata)) {
                continue;
            }
            metadata.getEntrypointKeys().stream().filter(key -> !key.equals("preLaunch") && !STARTS.contains(key))
                    .forEach(keys::add);
            for (ModDependency needed : metadata.getDependencies()) {
                if (needed.getKind() == ModDependency.Kind.DEPENDS && !ids.contains(needed.getModId())) {
                    hosts.add(needed.getModId());
                }
            }
        }
        List<Runnable> starts = new ArrayList<>();
        if (keys.isEmpty()) {
            return starts;
        }
        for (String host : hosts) {
            ModContainer mod = loader.getModContainer(host).orElse(null);
            if (mod == null || !(mod.getMetadata() instanceof LoaderModMetadata metadata)) {
                continue;
            }
            for (EntrypointMetadata entry : metadata.getEntrypoints(phase)) {
                String value = entry.getValue();
                String owner = (value.contains("::") ? value.substring(0, value.indexOf("::")) : value)
                        .replace('.', '/');
                byte[] bytes = read(mod, owner);
                for (Relay relay : bytes == null ? List.<Relay>of() : findRelays(bytes, keys)) {
                    starts.addAll(collect(ids, host, owner, relay));
                }
            }
        }
        return starts;
    }

    private static List<Runnable> collect(List<String> ids, String host, String owner, Relay relay) {
        List<Runnable> starts = new ArrayList<>();
        Handle code = relay.code();
        if (code == null) {
            LOGGER.info("[Hotwire] {} starts the mods under its key {} with code that needs more than the mod's"
                    + " entrypoint; {} are not started so until a restart", host, relay.key(), ids);
            return starts;
        }
        ClassLoader game = RelayedStarts.class.getClassLoader();
        try {
            Class<?> type = Class.forName(relay.type().replace('/', '.'), false, game);
            for (EntrypointContainer<?> entry : FabricLoader.getInstance().getEntrypointContainers(relay.key(), type)) {
                String id = entry.getProvider().getMetadata().getId();
                if (!ids.contains(id)) {
                    continue;
                }
                starts.add(() -> {
                    try {
                        run(code, type, entry.getEntrypoint(), game);
                        LOGGER.info("[Hotwire] {} started through {}'s {}, as {} runs it", id, host, relay.key(),
                                owner);
                    } catch (ReflectiveOperationException | LinkageError e) {
                        throw new IllegalStateException(id + " could not start through " + host + "'s " + relay.key()
                                + ": " + (e.getCause() == null ? e : e.getCause()), e);
                    }
                });
            }
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            LOGGER.info("[Hotwire] {}'s key {} is not run for {}: {}", host, relay.key(), ids, e.toString());
        }
        return starts;
    }

    private static void run(Handle code, Class<?> type, Object entrypoint, ClassLoader game)
            throws ReflectiveOperationException {
        if (code.getTag() == Opcodes.H_INVOKESTATIC) {
            Method method = Class.forName(code.getOwner().replace('/', '.'), true, game)
                    .getDeclaredMethod(code.getName(), type);
            method.setAccessible(true);
            method.invoke(null, entrypoint);
        } else {
            Method method = type.getMethod(code.getName());
            method.setAccessible(true);
            method.invoke(entrypoint);
        }
    }

    private static byte @Nullable [] read(ModContainer mod, String owner) {
        Path file = mod.findPath(owner + ".class").orElse(null);
        try {
            return file == null ? null : Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
    }

    static List<Relay> findRelays(byte[] bytes, Set<String> keys) {
        List<Relay> found = new ArrayList<>();
        ClassNode node = ClassNodes.read(bytes, 0);
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode at : method.instructions) {
                if (!(at instanceof MethodInsnNode call) || !call.name.equals(RELAY)
                        || !call.desc.equals(RELAY_DESCRIPTOR)) {
                    continue;
                }
                AbstractInsnNode code = findReal(at.getPrevious());
                AbstractInsnNode type = code == null ? null : findReal(code.getPrevious());
                AbstractInsnNode key = type == null ? null : findReal(type.getPrevious());
                if (!(key instanceof LdcInsnNode named) || !(named.cst instanceof String text) || !keys.contains(text)
                        || !(type instanceof LdcInsnNode typed) || !(typed.cst instanceof Type asked)) {
                    continue;
                }
                found.add(new Relay(text, asked.getInternalName(), findCode(code, asked)));
            }
        }
        return found;
    }

    private static @Nullable Handle findCode(@Nullable AbstractInsnNode made, Type asked) {
        if (!(made instanceof InvokeDynamicInsnNode lambda) || Type.getArgumentTypes(lambda.desc).length != 0
                || lambda.bsmArgs.length < 2 || !(lambda.bsmArgs[1] instanceof Handle code)) {
            return null;
        }
        boolean own = code.getTag() == Opcodes.H_INVOKESTATIC
                && code.getDesc().equals("(" + asked.getDescriptor() + ")V");
        boolean named = (code.getTag() == Opcodes.H_INVOKEINTERFACE || code.getTag() == Opcodes.H_INVOKEVIRTUAL)
                && code.getDesc().equals("()V");
        return own || named ? code : null;
    }

    private static @Nullable AbstractInsnNode findReal(@Nullable AbstractInsnNode from) {
        AbstractInsnNode at = from;
        while (at != null && at.getOpcode() < 0) {
            at = at.getPrevious();
        }
        return at;
    }
}
