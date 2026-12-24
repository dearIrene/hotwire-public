package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

public final class StaticCalls {
    private StaticCalls() {
    }

    public static Map<String, Set<String>> find(byte[] classBytes) {
        return find(classBytes, "()V", true);
    }

    public static Map<String, Set<String>> findGiven(byte[] classBytes, String desc) {
        return find(classBytes, desc, false);
    }

    private static Map<String, Set<String>> find(byte[] classBytes, String desc, boolean isStatic) {
        ClassNode node = ClassNodes.read(classBytes, ClassReader.SKIP_DEBUG);
        Map<String, Set<String>> found = new HashMap<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && (call.getOpcode() == Opcodes.INVOKESTATIC) == isStatic
                        && call.desc.equals(desc) && !call.owner.equals(node.name)) {
                    found.computeIfAbsent(call.owner, owner -> new HashSet<>()).add(call.name);
                }
            }
        }
        return Map.copyOf(found);
    }
}
