package dev.moon.hotwire.jar;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class PluginShape {
    private static final String CLASS_NODE = "Lorg/objectweb/asm/tree/ClassNode;";

    private PluginShape() {
    }

    private static final Set<String> REGISTRIES = Set.of("org/spongepowered/asm/mixin/injection/InjectionPoint",
            "org/spongepowered/asm/mixin/injection/selectors/TargetSelector",
            "org/spongepowered/asm/mixin/injection/struct/InjectionInfo");

    public static boolean transforms(String plugin, Function<String, byte @Nullable []> bytesOf) {
        return isShaping(plugin, bytesOf, true);
    }

    public static boolean isEditingClasses(String plugin, Function<String, byte @Nullable []> bytesOf) {
        return isShaping(plugin, bytesOf, false);
    }

    private static boolean isShaping(String plugin, Function<String, byte @Nullable []> bytesOf, boolean registering) {
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                return false;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                if ((method.name.equals("preApply") || method.name.equals("postApply"))
                        && method.desc.contains(CLASS_NODE) && readsClass(method)) {
                    return true;
                }
                if (registering && isRegisteringWithMixin(method)) {
                    return true;
                }
            }
            at = node.superName;
        }
        return false;
    }

    public static Set<String> findTexts(String plugin, Function<String, byte @Nullable []> bytesOf) {
        Set<String> texts = new HashSet<>();
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                break;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) {
                        texts.add(text);
                    }
                }
            }
            at = node.superName;
        }
        return texts;
    }

    public static boolean isReshapingFirstOnly(String plugin, Function<String, byte @Nullable []> bytesOf) {
        boolean first = false;
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                return false;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                boolean shapes = method.desc.contains(CLASS_NODE) && readsClass(method);
                if (isRegisteringWithMixin(method) || (shapes && method.name.equals("postApply"))) {
                    return false;
                }
                first |= shapes && method.name.equals("preApply");
            }
            at = node.superName;
        }
        return first;
    }

    private static boolean isRegisteringWithMixin(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.name.equals("register")
                    && REGISTRIES.contains(call.owner)) {
                return true;
            }
        }
        return false;
    }

    private static boolean readsClass(MethodNode method) {
        Type[] arguments = Type.getArgumentTypes(method.desc);
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        int classNode = -1;
        for (Type argument : arguments) {
            if (argument.getDescriptor().equals(CLASS_NODE)) {
                classNode = slot;
            }
            slot += argument.getSize();
        }
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == classNode) {
                return true;
            }
        }
        return false;
    }
}
