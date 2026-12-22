package dev.moon.hotwire.classfile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class ClassNodes {
    private ClassNodes() {
    }

    public static ClassNode read(byte[] bytes, int flags) {
        ClassNode node = new ClassNode();
        try {
            new ClassReader(bytes).accept(node, flags);
        } catch (IndexOutOfBoundsException | NullPointerException | NegativeArraySizeException e) {
            throw new IllegalArgumentException("no class file that can be read", e);
        }
        return node;
    }

    public static AbstractInsnNode makeDefault(Type type) {
        return new InsnNode(switch (type.getSort()) {
            case Type.LONG -> Opcodes.LCONST_0;
            case Type.FLOAT -> Opcodes.FCONST_0;
            case Type.DOUBLE -> Opcodes.DCONST_0;
            case Type.OBJECT, Type.ARRAY -> Opcodes.ACONST_NULL;
            default -> Opcodes.ICONST_0;
        });
    }

    public static boolean isSlotRead(MethodNode method, int slot) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof VarInsnNode load && load.var == slot && load.getOpcode() >= Opcodes.ILOAD
                    && load.getOpcode() <= Opcodes.ALOAD) {
                return true;
            }
        }
        return false;
    }

    public static boolean returnsArgument(MethodNode handler) {
        int slot = (handler.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        boolean returns = false;
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof VarInsnNode store && store.var == slot && store.getOpcode() == Opcodes.ASTORE) {
                return false;
            }
            if (insn.getOpcode() == Opcodes.ARETURN) {
                AbstractInsnNode before = insn.getPrevious();
                while (before instanceof LabelNode || before instanceof LineNumberNode) {
                    before = before.getPrevious();
                }
                if (!(before instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD || load.var != slot) {
                    return false;
                }
                returns = true;
            }
        }
        return returns;
    }
}
