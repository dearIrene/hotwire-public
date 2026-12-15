package dev.moon.hotwire.redefine;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class GuardUnwrap {
    private static final String OPERATION = "()Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
    private static final String THREW = "$threw";
    private static final Logger LOGGER = LoggerFactory.getLogger("Hotwire");
    private static final BasicValue NO_OBJECT = new BasicValue(Type.getObjectType("null"));

    private GuardUnwrap() {
    }

    static boolean apply(ClassNode node) {
        List<String> kept = new ArrayList<>();
        boolean changed = apply(node, kept);
        for (String why : kept) {
            LOGGER.info("[Hotwire] {} keeps a guard of Hotwire's as a wrapper: {}", node.name, why);
        }
        return changed;
    }

    static boolean apply(ClassNode node, List<String> kept) {
        if ((node.version & 0xFFFF) < Opcodes.V1_7) {
            return false;
        }
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>") || method.instructions.size() == 0) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof InvokeDynamicInsnNode made && made.desc.equals(OPERATION)) {
                    String why;
                    try {
                        why = unwrap(node, method, made);
                    } catch (AnalyzerException | RuntimeException e) {
                        why = e.toString();
                    }
                    changed |= why != null && why.isEmpty();
                    if (why != null && !why.isEmpty()) {
                        kept.add(method.name + ": " + why);
                    }
                }
            }
        }
        return changed;
    }

    private static @Nullable String unwrap(ClassNode node, MethodNode method, InvokeDynamicInsnNode made)
            throws AnalyzerException {
        if (!(findNext(made) instanceof MethodInsnNode guard) || !guard.owner.equals(node.name)
                || !guard.name.contains("$hotwire$") || made.bsmArgs.length < 2
                || !(made.bsmArgs[1] instanceof Handle bridged) || !bridged.getOwner().equals(node.name)) {
            return null;
        }
        int named = guard.name.lastIndexOf('$');
        Type answer = Type.getReturnType(guard.desc);
        boolean held = guard.getOpcode() != Opcodes.INVOKESTATIC;
        MethodNode threw = null;
        for (MethodNode each : node.methods) {
            if (each.name.endsWith(guard.name.substring(named) + THREW)
                    && each.desc.equals("(Ljava/lang/Throwable;)" + answer.getDescriptor())
                    && ((each.access & Opcodes.ACC_STATIC) == 0) == held) {
                threw = each;
            }
        }
        if (threw == null) {
            return null;
        }
        MethodNode handler = find(node, guard.name, guard.desc);
        MethodNode bridge = find(node, bridged.getName(), bridged.getDesc());
        if (handler == null || bridge == null || handler.tryCatchBlocks.isEmpty() || answer.getSize() > 1) {
            return "its handler or its bridge is not as expected";
        }
        MethodInsnNode wrapped = findWrapped(bridge, guard.desc);
        if (wrapped == null) {
            return "the call it wraps is not told from its bridge";
        }

        Frame<BasicValue> at = walkTo(node, method, made);
        int taken = Type.getArgumentTypes(guard.desc).length - 1 + (held ? 1 : 0);
        if (at == null || at.getStackSize() != taken) {
            return at == null ? "the types before it are not told" : "values wait beneath its call ("
                    + (at.getStackSize() - taken) + ")";
        }
        Object[] locals = describe(at);

        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode caught = new LabelNode();
        MethodInsnNode call = new MethodInsnNode(wrapped.getOpcode(), wrapped.owner, wrapped.name, wrapped.desc,
                wrapped.itf);
        InsnList direct = new InsnList();
        direct.add(start);
        direct.add(call);
        direct.add(end);
        if (held) {
            if (answer.getSort() != Type.VOID) {
                direct.add(new InsnNode(Opcodes.SWAP));
            }
            direct.add(new InsnNode(Opcodes.POP));
        }
        Object[] stack = answer.getSort() == Type.VOID ? new Object[0] : new Object[] {describe(answer)};
        LabelNode after = findFramed(guard);
        if (after == null) {
            after = new LabelNode();
            direct.add(after);
            direct.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, stack.length, stack));
            makeNextWhole(node.name, method, guard);
        }
        method.instructions.insert(guard, direct);
        method.instructions.remove(made);
        method.instructions.remove(guard);
        InsnList handled = new InsnList();
        handled.add(caught);
        handled.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 1, new Object[] {"java/lang/Throwable"}));
        if (held) {
            handled.add(new VarInsnNode(Opcodes.ALOAD, 0));
            handled.add(new InsnNode(Opcodes.SWAP));
        }
        handled.add(new MethodInsnNode(held ? Opcodes.INVOKESPECIAL : Opcodes.INVOKESTATIC, node.name, threw.name,
                threw.desc, (node.access & Opcodes.ACC_INTERFACE) != 0));
        handled.add(new JumpInsnNode(Opcodes.GOTO, after));
        method.instructions.add(handled);

        List<TryCatchBlockNode> blocks = new ArrayList<>();
        for (TryCatchBlockNode block : handler.tryCatchBlocks) {
            blocks.add(new TryCatchBlockNode(start, end, caught, block.type));
        }
        method.tryCatchBlocks.addAll(0, blocks);
        method.maxStack = Math.max(method.maxStack, at.getStackSize() + 2);
        return "";
    }

    private static @Nullable MethodInsnNode findWrapped(MethodNode bridge, String guard) {
        Type[] handed = Type.getArgumentTypes(guard);
        MethodInsnNode found = null;
        for (AbstractInsnNode insn : bridge.instructions) {
            if (insn instanceof MethodInsnNode call) {
                List<Type> takes = new ArrayList<>();
                if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                    takes.add(Type.getObjectType(call.owner));
                }
                takes.addAll(List.of(Type.getArgumentTypes(call.desc)));
                boolean same = takes.size() == handed.length - 1
                        && Type.getReturnType(call.desc).equals(Type.getReturnType(guard));
                for (int at = 0; same && at < takes.size(); at++) {
                    boolean itsObject = at == 0 && call.getOpcode() != Opcodes.INVOKESTATIC;
                    same = itsObject ? handed[0].getSort() == Type.OBJECT : takes.get(at).equals(handed[at]);
                }
                if (same && found != null) {
                    return null;
                }
                found = same ? call : found;
            }
        }
        return found;
    }

    private static @Nullable MethodNode find(ClassNode node, String name, String desc) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    private static @Nullable AbstractInsnNode findNext(AbstractInsnNode insn) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }

    private static @Nullable LabelNode findFramed(AbstractInsnNode insn) {
        LabelNode label = null;
        for (AbstractInsnNode next = insn.getNext(); next != null && next.getOpcode() < 0; next = next.getNext()) {
            if (next instanceof LabelNode here) {
                label = here;
            } else if (next instanceof FrameNode) {
                return label;
            }
        }
        return null;
    }

    private static void makeNextWhole(String owner, MethodNode method, AbstractInsnNode insn) {
        List<Object> locals = null;
        FrameNode next = null;
        for (AbstractInsnNode each : method.instructions) {
            if (each.equals(insn)) {
                next = findFrameAfter(each);
                if (next == null) {
                    return;
                }
            }
            if (each instanceof FrameNode frame) {
                locals = fold(owner, method, locals, frame);
                if (frame.equals(next)) {
                    List<Object> stack = frame.type == Opcodes.F_FULL || frame.type == Opcodes.F_SAME1
                            ? frame.stack : List.of();
                    frame.type = Opcodes.F_FULL;
                    frame.local = new ArrayList<>(locals);
                    frame.stack = new ArrayList<>(stack);
                    return;
                }
            }
        }
    }

    private static @Nullable FrameNode findFrameAfter(AbstractInsnNode insn) {
        for (AbstractInsnNode next = insn.getNext(); next != null; next = next.getNext()) {
            if (next instanceof FrameNode frame) {
                return frame;
            }
        }
        return null;
    }

    private static List<Object> fold(String owner, MethodNode method, @Nullable List<Object> before,
            FrameNode frame) {
        List<Object> locals = new ArrayList<>(before == null ? describeStart(owner, method) : before);
        switch (frame.type) {
            case Opcodes.F_FULL, Opcodes.F_NEW -> {
                locals.clear();
                locals.addAll(frame.local);
            }
            case Opcodes.F_APPEND -> locals.addAll(frame.local);
            case Opcodes.F_CHOP -> {
                for (int cut = 0; cut < frame.local.size() && !locals.isEmpty(); cut++) {
                    locals.remove(locals.size() - 1);
                }
            }
            default -> {
            }
        }
        return locals;
    }

    private static List<Object> describeStart(String owner, MethodNode method) {
        List<Object> locals = new ArrayList<>();
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            locals.add(owner);
        }
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            locals.add(describe(argument));
        }
        return locals;
    }

    private static Object describe(Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> Opcodes.INTEGER;
            case Type.FLOAT -> Opcodes.FLOAT;
            case Type.LONG -> Opcodes.LONG;
            case Type.DOUBLE -> Opcodes.DOUBLE;
            default -> type.getInternalName();
        };
    }

    private static @Nullable Frame<BasicValue> walkTo(ClassNode node, MethodNode method, AbstractInsnNode target)
            throws AnalyzerException {
        List<Object> locals = null;
        FrameNode nearest = null;
        for (AbstractInsnNode each : method.instructions) {
            if (each.equals(target)) {
                break;
            }
            if (each instanceof FrameNode frame) {
                locals = fold(node.name, method, locals, frame);
                nearest = frame;
            }
        }
        if (locals == null) {
            locals = describeStart(node.name, method);
        }
        Frame<BasicValue> frame = new Frame<>(method.maxLocals + 2, method.maxStack + 4);
        Types types = new Types();
        int slot = 0;
        for (Object local : locals) {
            BasicValue value = read(local);
            if (value == null) {
                return null;
            }
            frame.setLocal(slot++, value);
            if (value.getSize() == 2) {
                frame.setLocal(slot++, BasicValue.UNINITIALIZED_VALUE);
            }
        }
        while (slot < method.maxLocals + 2) {
            frame.setLocal(slot++, BasicValue.UNINITIALIZED_VALUE);
        }
        if (nearest != null && (nearest.type == Opcodes.F_FULL || nearest.type == Opcodes.F_SAME1)) {
            for (Object held : nearest.stack) {
                BasicValue value = read(held);
                if (value == null) {
                    return null;
                }
                frame.push(value);
            }
        }
        for (AbstractInsnNode each = nearest == null ? method.instructions.getFirst() : nearest.getNext();
                each != null && !each.equals(target); each = each.getNext()) {
            if (each.getOpcode() == Opcodes.JSR || each.getOpcode() == Opcodes.RET) {
                return null;
            }
            if (each.getOpcode() >= 0) {
                frame.execute(each, types);
            }
        }
        return frame;
    }

    private static @Nullable BasicValue read(Object described) {
        if (described instanceof String name) {
            return new BasicValue(Type.getObjectType(name));
        }
        if (Opcodes.INTEGER.equals(described)) {
            return BasicValue.INT_VALUE;
        } else if (Opcodes.FLOAT.equals(described)) {
            return BasicValue.FLOAT_VALUE;
        } else if (Opcodes.LONG.equals(described)) {
            return BasicValue.LONG_VALUE;
        } else if (Opcodes.DOUBLE.equals(described)) {
            return BasicValue.DOUBLE_VALUE;
        } else if (Opcodes.NULL.equals(described)) {
            return NO_OBJECT;
        } else if (Opcodes.TOP.equals(described)) {
            return BasicValue.UNINITIALIZED_VALUE;
        }
        return null;
    }

    private static Object[] describe(Frame<BasicValue> frame) {
        List<Object> locals = new ArrayList<>();
        for (int slot = 0; slot < frame.getLocals(); slot++) {
            BasicValue value = frame.getLocal(slot);
            if (value.getType() == null) {
                locals.add(Opcodes.TOP);
            } else if (value.getType().getInternalName().equals("null")) {
                locals.add(Opcodes.NULL);
            } else {
                locals.add(describe(value.getType()));
                slot += value.getSize() - 1;
            }
        }
        while (!locals.isEmpty() && Opcodes.TOP.equals(locals.get(locals.size() - 1))) {
            locals.remove(locals.size() - 1);
        }
        return locals.toArray();
    }

    private static final class Types extends BasicInterpreter {
        Types() {
            super(Opcodes.ASM9);
        }

        @Override
        public @Nullable BasicValue newValue(@Nullable Type type) {
            if (type != null && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
                return new BasicValue(type);
            }
            return super.newValue(type);
        }

        @Override
        public BasicValue newOperation(AbstractInsnNode insn) throws AnalyzerException {
            return insn.getOpcode() == Opcodes.ACONST_NULL ? NO_OBJECT : super.newOperation(insn);
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue first, BasicValue second)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.AALOAD && first.getType() != null
                    && first.getType().getSort() == Type.ARRAY) {
                Type inner = Type.getType(first.getType().getDescriptor().substring(1));
                return new BasicValue(inner);
            }
            return super.binaryOperation(insn, first, second);
        }
    }
}
