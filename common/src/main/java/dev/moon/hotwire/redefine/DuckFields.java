package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class DuckFields {
    private DuckFields() {
    }

    static void reach(ClassNode mixed, Set<String> ducks, Function<String, byte @Nullable []> classBytes) {
        if (ducks.isEmpty()) {
            return;
        }
        Set<String> own = new HashSet<>();
        mixed.fields.forEach(field -> own.add(field.name + field.desc));
        Map<String, String> declaring = null;
        for (MethodNode method : mixed.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                        && field.owner.equals(mixed.name) && !own.contains(field.name + field.desc)) {
                    if (declaring == null) {
                        declaring = findDeclaring(ducks, classBytes);
                    }
                    field.owner = declaring.getOrDefault(field.name + field.desc, field.owner);
                }
            }
        }
    }

    private static Map<String, String> findDeclaring(Set<String> ducks,
            Function<String, byte @Nullable []> classBytes) {
        Map<String, String> declaring = new HashMap<>();
        for (String duck : ducks) {
            byte[] bytes = classBytes.apply(duck);
            if (bytes != null) {
                ClassNodes.read(bytes, ClassReader.SKIP_CODE).fields
                        .forEach(field -> declaring.putIfAbsent(field.name + field.desc, duck));
            }
        }
        return declaring;
    }
}
