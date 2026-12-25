package dev.moon.hotwire.redefine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;
import org.objectweb.asm.tree.analysis.Value;

final class NullArguments {
    private final String owner;
    private final Map<MethodNode, Frame<PushKind> @Nullable []> frames = new HashMap<>();

    private final boolean framed;

    NullArguments(ClassNode node) {
        this.owner = node.name;
        this.framed = (node.version & 0xFFFF) >= Opcodes.V1_7;
    }

    boolean isNull(MethodNode method, MethodInsnNode call, int argument) {
        Boolean near = this.framed ? isNullNear(call, argument) : null;
        if (near != null) {
            return near;
        }
        Frame<PushKind>[] all = this.frames.computeIfAbsent(method, this::findFrames);
        int at = method.instructions.indexOf(call);
        Frame<PushKind> frame = all == null || at < 0 || at >= all.length ? null : all[at];
        if (frame == null) {
            return false;
        }
        int count = Type.getArgumentTypes(call.desc).length;
        int slot = frame.getStackSize() - count + argument;
        if (slot < 0 || slot >= frame.getStackSize()) {
            return false;
        }
        return frame.getStack(slot).kind == PushKind.NULL;
    }

    private static @Nullable Boolean isNullNear(MethodInsnNode call, int argument) {
        int down = Type.getArgumentTypes(call.desc).length - argument;
        for (AbstractInsnNode insn = call.getPrevious(); insn != null; insn = insn.getPrevious()) {
            int opcode = insn.getOpcode();

            Integer change = insn instanceof FrameNode || opcode == Opcodes.GOTO
                    || (opcode >= Opcodes.DUP && opcode <= Opcodes.SWAP) ? null : StackEffect.of(insn);
            if (change == null) {
                return null;
            }
            if (down <= StackEffect.countPut(insn, change)) {
                return opcode == Opcodes.ACONST_NULL;
            }
            down -= change;
        }
        return null;
    }

    private Frame<PushKind> @Nullable [] findFrames(MethodNode method) {
        boolean pushesNull = false;
        for (AbstractInsnNode insn : method.instructions) {
            pushesNull |= insn.getOpcode() == Opcodes.ACONST_NULL;
        }
        if (!pushesNull) {
            return null;
        }
        try {
            return new Analyzer<>(new ByPush()).analyze(this.owner, method);
        } catch (AnalyzerException | RuntimeException e) {
            return null;
        }
    }

    static final class PushKind implements Value {
        static final int NONE = 0;
        static final int NULL = 1;
        static final int OTHER = 2;
        private static final PushKind[][] ALL = {
            {new PushKind(NONE, 1), new PushKind(NULL, 1), new PushKind(OTHER, 1)},
            {new PushKind(NONE, 2), new PushKind(NULL, 2), new PushKind(OTHER, 2)}};

        final int kind;
        private final int size;

        private PushKind(int kind, int size) {
            this.kind = kind;
            this.size = size;
        }

        static PushKind of(int kind, int size) {
            return ALL[size == 2 ? 1 : 0][kind];
        }

        @Override
        public int getSize() {
            return this.size;
        }
    }

    static final class ByPush extends Interpreter<PushKind> {
        ByPush() {
            super(Opcodes.ASM9);
        }

        @Override
        public @Nullable PushKind newValue(@Nullable Type type) {
            return Type.VOID_TYPE.equals(type) ? null : PushKind.of(PushKind.NONE, type == null ? 1 : type.getSize());
        }

        @Override
        public PushKind newOperation(AbstractInsnNode insn) {
            int size = switch (insn.getOpcode()) {
                case Opcodes.LCONST_0, Opcodes.LCONST_1, Opcodes.DCONST_0, Opcodes.DCONST_1 -> 2;
                case Opcodes.LDC -> {
                    Object value = ((LdcInsnNode) insn).cst;
                    yield value instanceof Long || value instanceof Double ? 2 : 1;
                }
                case Opcodes.GETSTATIC -> Type.getType(((FieldInsnNode) insn).desc).getSize();
                default -> 1;
            };
            return PushKind.of(insn.getOpcode() == Opcodes.ACONST_NULL ? PushKind.NULL : PushKind.OTHER, size);
        }

        @Override
        public PushKind copyOperation(AbstractInsnNode insn, PushKind value) {
            return PushKind.of(PushKind.OTHER, value.getSize());
        }

        @Override
        public PushKind unaryOperation(AbstractInsnNode insn, PushKind value) {
            int size = switch (insn.getOpcode()) {
                case Opcodes.LNEG, Opcodes.DNEG, Opcodes.I2L, Opcodes.I2D, Opcodes.L2D, Opcodes.F2L, Opcodes.F2D,
                     Opcodes.D2L -> 2;
                case Opcodes.GETFIELD -> Type.getType(((FieldInsnNode) insn).desc).getSize();
                default -> 1;
            };
            return PushKind.of(PushKind.OTHER, size);
        }

        @Override
        public PushKind binaryOperation(AbstractInsnNode insn, PushKind value1, PushKind value2) {
            int size = switch (insn.getOpcode()) {
                case Opcodes.LALOAD, Opcodes.DALOAD, Opcodes.LADD, Opcodes.DADD, Opcodes.LSUB, Opcodes.DSUB,
                     Opcodes.LMUL, Opcodes.DMUL, Opcodes.LDIV, Opcodes.DDIV, Opcodes.LREM, Opcodes.DREM, Opcodes.LSHL,
                     Opcodes.LSHR, Opcodes.LUSHR, Opcodes.LAND, Opcodes.LOR, Opcodes.LXOR -> 2;
                default -> 1;
            };
            return PushKind.of(PushKind.OTHER, size);
        }

        @Override
        public PushKind ternaryOperation(AbstractInsnNode insn, PushKind value1, PushKind value2, PushKind value3) {
            return PushKind.of(PushKind.OTHER, 1);
        }

        @Override
        public PushKind naryOperation(AbstractInsnNode insn, List<? extends PushKind> values) {
            int opcode = insn.getOpcode();
            String desc = opcode == Opcodes.MULTIANEWARRAY ? "()V"
                    : opcode == Opcodes.INVOKEDYNAMIC ? ((InvokeDynamicInsnNode) insn).desc
                    : ((MethodInsnNode) insn).desc;
            int size = opcode == Opcodes.MULTIANEWARRAY ? 1 : Type.getReturnType(desc).getSize();
            return PushKind.of(PushKind.OTHER, size);
        }

        @Override
        public void returnOperation(AbstractInsnNode insn, PushKind value, PushKind expected) {
        }

        @Override
        public PushKind merge(PushKind value1, PushKind value2) {
            int size = Math.min(value1.getSize(), value2.getSize());
            int kind = value1.kind == PushKind.NONE ? value2.kind
                    : value2.kind == PushKind.NONE || value1.kind == value2.kind ? value1.kind : PushKind.OTHER;
            return PushKind.of(kind, size);
        }
    }
}
