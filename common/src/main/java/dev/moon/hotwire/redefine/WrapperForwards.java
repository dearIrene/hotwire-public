package dev.moon.hotwire.redefine;

import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

final class WrapperForwards {
    private WrapperForwards() {
    }

    private static final Set<String> OWN_ANSWERS = Set.of("equals", "hashCode", "toString", "compareTo", "compare",
            "finalize");

    static @Nullable FieldNode findInner(ClassNode node) {
        FieldNode inner = findField(node);
        if (inner == null) {
            return null;
        }
        boolean any = false;
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC
                    | Opcodes.ACC_BRIDGE)) != 0 || method.name.charAt(0) == '<' || OWN_ANSWERS.contains(method.name)) {
                continue;
            }
            if (findForwardedCall(method, inner) == null) {
                return null;
            }
            any = true;
        }
        return any ? inner : null;
    }

    private static @Nullable FieldNode findField(ClassNode node) {
        FieldNode found = null;
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            if (found != null) {
                return null;
            }
            found = field;
        }
        return found != null && isOwnKind(node.interfaces, found.desc) ? found : null;
    }

    static boolean isOwnKind(Iterable<String> interfaces, String desc) {
        for (String type : interfaces) {
            if (desc.length() == type.length() + 2 && desc.charAt(0) == 'L' && desc.startsWith(type, 1)) {
                return true;
            }
        }
        return false;
    }

    static @Nullable MethodInsnNode findForwardedCall(MethodNode method, FieldNode inner) {
        if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_BRIDGE)) != 0 || method.name.charAt(0) == '<'
                || OWN_ANSWERS.contains(method.name)) {
            return null;
        }
        String type = Type.getType(inner.desc).getInternalName();
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                    && call.owner.equals(type) && call.name.equals(method.name) && fits(method.desc, call.desc)
                    && isHandedOwn(call, method, inner) && isAnswerReturned(call, method)) {
                return call;
            }
        }
        return null;
    }

    private static boolean isHandedOwn(MethodInsnNode call, MethodNode method, FieldNode inner) {
        Type[] arguments = Type.getArgumentTypes(method.desc);
        int slot = 1;
        for (Type argument : arguments) {
            slot += argument.getSize();
        }
        AbstractInsnNode at = findReal(call.getPrevious(), false);
        for (int index = arguments.length - 1; index >= 0; index--) {
            slot -= arguments[index].getSize();
            if (!(at instanceof VarInsnNode load) || load.getOpcode() != arguments[index].getOpcode(Opcodes.ILOAD)
                    || load.var != slot) {
                return false;
            }
            at = findReal(at.getPrevious(), false);
        }
        if (!(at instanceof FieldInsnNode read) || read.getOpcode() != Opcodes.GETFIELD
                || !read.name.equals(inner.name) || !read.desc.equals(inner.desc)) {
            return false;
        }
        return findReal(at.getPrevious(), false) instanceof VarInsnNode self && self.getOpcode() == Opcodes.ALOAD
                && self.var == 0;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isAnswerReturned(MethodInsnNode call, MethodNode method) {
        Type returned = Type.getReturnType(method.desc);
        if (returned.getSort() == Type.VOID) {
            return true;
        }
        AbstractInsnNode next = skipCast(findReal(call.getNext(), true));
        int returning = returned.getOpcode(Opcodes.IRETURN);
        if (next != null && next.getOpcode() == returning) {
            return true;
        }
        if (!(next instanceof VarInsnNode store) || store.getOpcode() != returned.getOpcode(Opcodes.ISTORE)) {
            return false;
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn != store && insn instanceof VarInsnNode other && other.var == store.var
                    && other.getOpcode() >= Opcodes.ISTORE && other.getOpcode() <= Opcodes.ASTORE) {
                return false;
            }
            if (insn.getOpcode() == returning) {
                AbstractInsnNode before = findReal(insn.getPrevious(), false);
                if (before != null && before.getOpcode() == Opcodes.CHECKCAST) {
                    before = findReal(before.getPrevious(), false);
                }
                if (!(before instanceof VarInsnNode load) || load.var != store.var
                        || load.getOpcode() != returned.getOpcode(Opcodes.ILOAD)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static @Nullable AbstractInsnNode skipCast(@Nullable AbstractInsnNode insn) {
        return insn != null && insn.getOpcode() == Opcodes.CHECKCAST ? findReal(insn.getNext(), true) : insn;
    }

    private static @Nullable AbstractInsnNode findReal(@Nullable AbstractInsnNode from, boolean forward) {
        AbstractInsnNode insn = from;
        while (insn != null && insn.getOpcode() < 0) {
            insn = forward ? insn.getNext() : insn.getPrevious();
        }
        return insn;
    }

    static boolean isBridgeOfForwarded(ClassNode node, MethodNode method, FieldNode inner) {
        if ((method.access & Opcodes.ACC_BRIDGE) == 0) {
            return false;
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(node.name) && call.name.equals(method.name)) {
                for (MethodNode target : node.methods) {
                    if (target.name.equals(call.name) && target.desc.equals(call.desc)) {
                        return findForwardedCall(target, inner) != null;
                    }
                }
            }
        }
        return false;
    }

    private static boolean fits(String desc, String interfaceDesc) {
        Type[] own = Type.getArgumentTypes(desc);
        Type[] theirs = Type.getArgumentTypes(interfaceDesc);
        if (own.length != theirs.length) {
            return false;
        }
        for (int at = 0; at < own.length; at++) {
            if (!fits(own[at], theirs[at])) {
                return false;
            }
        }
        return fits(Type.getReturnType(desc), Type.getReturnType(interfaceDesc));
    }

    private static boolean fits(Type own, Type theirs) {
        boolean reference = own.getSort() == Type.OBJECT || own.getSort() == Type.ARRAY;
        return own.equals(theirs) || (reference && theirs.getDescriptor().equals("Ljava/lang/Object;"));
    }

    static InsnList make(String owner, MethodNode method, MethodInsnNode forwarded, FieldNode inner, String holder) {
        InsnList site = new InsnList();
        LabelNode go = new LabelNode();
        site.add(new FieldInsnNode(Opcodes.GETSTATIC, holder, TripwireSites.OFF, "Z"));
        site.add(new JumpInsnNode(Opcodes.IFEQ, go));

        site.add(new VarInsnNode(Opcodes.ALOAD, 0));
        site.add(new FieldInsnNode(Opcodes.GETFIELD, owner, inner.name, inner.desc));
        site.add(new JumpInsnNode(Opcodes.IFNULL, go));
        site.add(new VarInsnNode(Opcodes.ALOAD, 0));
        site.add(new FieldInsnNode(Opcodes.GETFIELD, owner, inner.name, inner.desc));
        int slot = 1;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            site.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), slot));
            slot += argument.getSize();
        }
        site.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, forwarded.owner, forwarded.name, forwarded.desc, true));
        Type returned = Type.getReturnType(method.desc);
        if (!returned.equals(Type.getReturnType(forwarded.desc))) {
            site.add(new TypeInsnNode(Opcodes.CHECKCAST, returned.getInternalName()));
        }
        site.add(new InsnNode(returned.getOpcode(Opcodes.IRETURN)));
        site.add(go);
        if (!TripwireSites.startsWithFrame(method)) {
            site.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        return site;
    }
}
