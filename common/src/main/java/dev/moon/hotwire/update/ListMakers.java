package dev.moon.hotwire.update;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

final class ListMakers {
    private static final Pattern PLAIN = Pattern.compile("java/lang/(Object|Enum|Record|Iterable|CharSequence|Number"
            + "|Comparable|Boolean|Byte|Short|Character|Integer|Long|Float|Double|String|StringBuilder|Math|\\w*Exception)"
            + "|java/util/Locale|java/util/(Abstract|Array|Linked|Hash|Tree|Enum|Identity)?(Hash|Tree)?"
            + "(Collection|Collections|Arrays|Objects|Optional|Iterator|List|Map|Set|Map\\$Entry)");

    private final Map<String, byte[]> jar;
    private final Map<String, ClassNode> nodes = new HashMap<>();

    private ListMakers(Map<String, byte[]> jar) {
        this.jar = jar;
    }

    static boolean isMaker(String method, Map<String, byte[]> running, Map<String, byte[]> incoming) {
        return new ListMakers(running).isMaker(method) && new ListMakers(incoming).isMaker(method);
    }

    private boolean isMaker(String at) {
        String desc = at.substring(at.indexOf('('));
        Type made = Type.getReturnType(desc);
        MethodNode method = this.findMethod(at);
        if (!desc.startsWith("()") || made.getSort() != Type.OBJECT || method == null
                || (method.access & Opcodes.ACC_STATIC) == 0 || this.findNode(made.getInternalName()) == null) {
            return false;
        }

        Set<String> types = new HashSet<>();
        Set<String> called = new HashSet<>();
        Set<String> seen = new HashSet<>();
        Deque<String> waiting = new ArrayDeque<>(Set.of(at));
        while (!waiting.isEmpty()) {
            String next = waiting.poll();
            if (!seen.add(next)) {
                continue;
            }
            int dot = next.indexOf('.');
            ClassNode node = this.findNode(next.substring(0, dot));
            if (node == null) {
                if (!isPlain(next.substring(0, dot))) {
                    return false;
                }
                continue;
            }
            MethodNode code = this.findMethod(next);
            if (code == null) {
                waiting.add(node.superName + next.substring(dot));
                continue;
            }
            for (AbstractInsnNode insn : code.instructions) {
                if (!this.isHarmless(insn)) {
                    return false;
                }
                if (insn instanceof TypeInsnNode type && insn.getOpcode() == Opcodes.NEW && types.add(type.desc)) {
                    called.forEach(member -> waiting.add(type.desc + "." + member));
                } else if (insn instanceof MethodInsnNode call && !call.owner.startsWith("[")) {
                    String member = call.name + call.desc;
                    waiting.add(call.owner + "." + member);
                    if ((insn.getOpcode() == Opcodes.INVOKEVIRTUAL || insn.getOpcode() == Opcodes.INVOKEINTERFACE)
                            && this.findNode(call.owner) != null && called.add(member)) {
                        types.forEach(type -> waiting.add(type + "." + member));
                    }
                }
            }
        }
        return true;
    }

    private boolean isHarmless(AbstractInsnNode insn) {
        if (insn instanceof InvokeDynamicInsnNode dynamic) {
            return dynamic.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory");
        }
        if (insn instanceof FieldInsnNode field) {
            return switch (field.getOpcode()) {
                case Opcodes.PUTSTATIC -> false;
                case Opcodes.GETSTATIC -> this.isConstant(Type.getType(field.desc));
                default -> true;
            };
        }
        return true;
    }

    private boolean isConstant(Type type) {
        if (type.getSort() != Type.OBJECT) {
            return type.getSort() != Type.ARRAY;
        }
        ClassNode node = this.findNode(type.getInternalName());
        String name = type.getInternalName();
        return node == null ? name.equals("java/util/Locale") || (name.startsWith("java/lang/") && isPlain(name)
                && !name.equals("java/lang/Object")) : (node.access & Opcodes.ACC_ENUM) != 0;
    }

    private static boolean isPlain(String owner) {
        return PLAIN.matcher(owner).matches();
    }

    private @Nullable ClassNode findNode(String name) {
        byte[] bytes = this.jar.get(name + ".class");
        return bytes == null ? null : this.nodes.computeIfAbsent(name, any -> ClassNodes.read(bytes,
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES));
    }

    private @Nullable MethodNode findMethod(String at) {
        int dot = at.indexOf('.');
        ClassNode node = this.findNode(at.substring(0, dot));
        if (node != null) {
            for (MethodNode method : node.methods) {
                if (at.substring(dot + 1).equals(method.name + method.desc)) {
                    return method;
                }
            }
        }
        return null;
    }
}
