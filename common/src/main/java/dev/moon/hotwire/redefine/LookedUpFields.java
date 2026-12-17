package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

final class LookedUpFields {
    private static final String LOOKUP = "java/lang/invoke/MethodHandles$Lookup";
    private static final Set<String> FINDS = Set.of("findVarHandle", "findStaticVarHandle", "findGetter",
            "findSetter", "findStaticGetter", "findStaticSetter");

    private LookedUpFields() {
    }

    static @Nullable String find(ClassNode running, ClassNode mixed, List<FieldNode> added,
            Function<String, byte @Nullable []> classBytes) {
        if (added.isEmpty()) {
            return null;
        }
        Set<String> names = new HashSet<>();
        added.forEach(field -> names.add(field.name));
        String found = findIn(mixed, mixed.name, names);
        if (found != null) {
            return found;
        }
        Set<String> reached = findReached(mixed);
        reached.removeAll(findReached(running));
        reached.remove(mixed.name);
        for (String owner : reached) {
            byte[] bytes = isAsked(owner) ? classBytes.apply(owner) : null;

            if (bytes != null && ClassBytes.mentions(bytes, LOOKUP)) {
                found = findIn(ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES), mixed.name,
                        names);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static @Nullable String findIn(ClassNode node, String target, Set<String> names) {
        for (MethodNode method : node.methods) {
            String named = null;
            boolean targeted = false;
            boolean finds = false;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text && names.contains(text)) {
                    named = text;
                } else if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type type
                        && type.getSort() == Type.OBJECT && type.getInternalName().equals(target)) {
                    targeted = true;
                } else if (insn instanceof MethodInsnNode call && call.owner.equals(LOOKUP)
                        && FINDS.contains(call.name)) {
                    finds = true;
                }
            }
            if (named != null && targeted && finds) {
                return named;
            }
        }
        return null;
    }

    private static Set<String> findReached(ClassNode node) {
        Set<String> owners = new LinkedHashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call) {
                    owners.add(call.owner);
                } else if (insn instanceof FieldInsnNode field) {
                    owners.add(field.owner);
                } else if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW) {
                    owners.add(type.desc);
                }
            }
        }
        return owners;
    }

    private static boolean isAsked(String owner) {
        return !owner.startsWith("[") && !owner.startsWith("java/") && !owner.startsWith("javax/")
                && !owner.startsWith("jdk/") && !owner.startsWith("sun/");
    }
}
