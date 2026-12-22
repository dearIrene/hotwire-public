package dev.moon.hotwire.redefine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

final class SetupCalls {
    private static final String RETURNABLE =
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
    private static final String WITH_RESULT = "(Ljava/lang/String;ZLjava/lang/Object;)V";

    private SetupCalls() {
    }

    static Map<String, InsnList> find(ClassNode node, Set<String> methods, Set<String> gained) {
        Map<String, InsnList> found = new LinkedHashMap<>();
        MethodNode setup = ArgumentInitializers.findMethod(node, "<clinit>", "()V");
        for (MethodNode method : node.methods) {
            if (setup == null || !methods.contains(method.name)
                    || Type.getReturnType(method.desc).getSort() < Type.ARRAY) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode hook && hook.owner.equals(node.name)
                        && gained.contains(ChangedStatics.makeKey(hook.name) + hook.desc)
                        && isAtEnd(node, method, hook)) {
                    InsnList again = callForEach(node, setup, method, hook);
                    if (again != null) {
                        found.put(ChangedStatics.makeKey(hook.name) + hook.desc, again);
                    }
                }
            }
        }
        return found;
    }

    private static boolean isAtEnd(ClassNode node, MethodNode method, MethodInsnNode hook) {
        String arguments = method.desc.substring(1, method.desc.indexOf(')'));
        MethodNode handler = ArgumentInitializers.findMethod(node, hook.name, hook.desc);
        if (handler == null || !hook.desc.equals("(" + arguments + "L" + RETURNABLE + ";)V")
                || !(findBefore(hook) instanceof MethodInsnNode made) || !made.owner.equals(RETURNABLE)
                || !made.desc.equals(WITH_RESULT)) {
            return false;
        }
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof MethodInsnNode call && (call.name.equals("setReturnValue")
                    || call.name.equals("cancel"))) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable InsnList callForEach(ClassNode node, MethodNode setup, MethodNode method,
            MethodInsnNode hook) {
        int count = Type.getArgumentCount(method.desc);
        InsnList again = new InsnList();
        for (AbstractInsnNode insn : setup.instructions) {
            if (!(insn instanceof MethodInsnNode call) || !call.owner.equals(node.name)
                    || !call.name.equals(method.name) || !call.desc.equals(method.desc)) {
                continue;
            }
            InsnList constants = new InsnList();
            AbstractInsnNode at = call;
            for (int index = 0; index < count; index++) {
                at = findBefore(at);
                if (at == null || !isConstant(at)) {
                    return null;
                }
                constants.insert(at.clone(null));
            }
            AbstractInsnNode kept = call.getNext();
            while (kept instanceof LabelNode || kept instanceof LineNumberNode) {
                kept = kept.getNext();
            }
            if (!(kept instanceof FieldInsnNode result) || result.getOpcode() != Opcodes.PUTSTATIC) {
                return null;
            }
            again.add(constants);
            again.add(new TypeInsnNode(Opcodes.NEW, RETURNABLE));
            again.add(new InsnNode(Opcodes.DUP));
            again.add(new LdcInsnNode(method.name));
            again.add(new InsnNode(Opcodes.ICONST_0));
            again.add(new FieldInsnNode(Opcodes.GETSTATIC, result.owner, result.name, result.desc));
            again.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, RETURNABLE, "<init>", WITH_RESULT, false));
            again.add(new MethodInsnNode(Opcodes.INVOKESTATIC, hook.owner, hook.name, hook.desc, hook.itf));
        }
        return again.size() == 0 ? null : again;
    }

    private static boolean isConstant(AbstractInsnNode insn) {
        return insn instanceof LdcInsnNode || (insn instanceof IntInsnNode && insn.getOpcode() != Opcodes.NEWARRAY)
                || (insn.getOpcode() >= Opcodes.ACONST_NULL && insn.getOpcode() <= Opcodes.DCONST_1);
    }

    private static @Nullable AbstractInsnNode findBefore(AbstractInsnNode insn) {
        AbstractInsnNode before = insn.getPrevious();
        while (before instanceof LabelNode || before instanceof LineNumberNode) {
            before = before.getPrevious();
        }
        return before;
    }
}
