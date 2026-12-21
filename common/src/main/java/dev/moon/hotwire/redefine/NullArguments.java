package dev.moon.hotwire.redefine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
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
    private final Map<MethodNode, Frame<Pushed> @Nullable []> frames = new HashMap<>();

    NullArguments(String owner) {
        this.owner = owner;
    }

    boolean isNull(MethodNode method, MethodInsnNode call, int argument) {
        Frame<Pushed>[] all = this.frames.computeIfAbsent(method, this::findFrames);
        int at = method.instructions.indexOf(call);
        Frame<Pushed> frame = all == null || at < 0 || at >= all.length ? null : all[at];
        if (frame == null) {
            return false;
        }
        int count = Type.getArgumentTypes(call.desc).length;
        int slot = frame.getStackSize() - count + argument;
        if (slot < 0 || slot >= frame.getStackSize()) {
            return false;
        }
        return frame.getStack(slot).kind == Pushed.NULL;
    }

    private Frame<Pushed> @Nullable [] findFrames(MethodNode method) {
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

    static final class Pushed implements Value {
        static final int NONE = 0;
        static final int NULL = 1;
        static final int OTHER = 2;
        private static final Pushed[][] ALL = {
            {new Pushed(NONE, 1), new Pushed(NULL, 1), new Pushed(OTHER, 1)},
            {new Pushed(NONE, 2), new Pushed(NULL, 2), new Pushed(OTHER, 2)}};

        final int kind;
        private final int size;

        private Pushed(int kind, int size) {
            this.kind = kind;
            this.size = size;
        }

        static Pushed of(int kind, int size) {
            return ALL[size == 2 ? 1 : 0][kind];
        }

        @Override
        public int getSize() {
            return this.size;
        }
    }

    static final class ByPush extends Interpreter<Pushed> implements Opcodes {
        ByPush() {
            super(Opcodes.ASM9);
        }

        @Override
        public @Nullable Pushed newValue(@Nullable Type type) {
            return Type.VOID_TYPE.equals(type) ? null : Pushed.of(Pushed.NONE, type == null ? 1 : type.getSize());
        }

        @Override
        public Pushed newOperation(AbstractInsnNode insn) {
            int size = switch (insn.getOpcode()) {
                case LCONST_0, LCONST_1, DCONST_0, DCONST_1 -> 2;
                case LDC -> {
                    Object value = ((LdcInsnNode) insn).cst;
                    yield value instanceof Long || value instanceof Double ? 2 : 1;
                }
                case GETSTATIC -> Type.getType(((FieldInsnNode) insn).desc).getSize();
                default -> 1;
            };
            return Pushed.of(insn.getOpcode() == ACONST_NULL ? Pushed.NULL : Pushed.OTHER, size);
        }

        @Override
        public Pushed copyOperation(AbstractInsnNode insn, Pushed value) {
            return Pushed.of(Pushed.OTHER, value.getSize());
        }

        @Override
        public Pushed unaryOperation(AbstractInsnNode insn, Pushed value) {
            int size = switch (insn.getOpcode()) {
                case LNEG, DNEG, I2L, I2D, L2D, F2L, F2D, D2L -> 2;
                case GETFIELD -> Type.getType(((FieldInsnNode) insn).desc).getSize();
                default -> 1;
            };
            return Pushed.of(Pushed.OTHER, size);
        }

        @Override
        public Pushed binaryOperation(AbstractInsnNode insn, Pushed value1, Pushed value2) {
            int size = switch (insn.getOpcode()) {
                case LALOAD, DALOAD, LADD, DADD, LSUB, DSUB, LMUL, DMUL, LDIV, DDIV, LREM, DREM, LSHL, LSHR, LUSHR,
                     LAND, LOR, LXOR -> 2;
                default -> 1;
            };
            return Pushed.of(Pushed.OTHER, size);
        }

        @Override
        public Pushed ternaryOperation(AbstractInsnNode insn, Pushed value1, Pushed value2, Pushed value3) {
            return Pushed.of(Pushed.OTHER, 1);
        }

        @Override
        public Pushed naryOperation(AbstractInsnNode insn, List<? extends Pushed> values) {
            int opcode = insn.getOpcode();
            int size = opcode == MULTIANEWARRAY ? 1
                    : opcode == INVOKEDYNAMIC ? Type.getReturnType(((InvokeDynamicInsnNode) insn).desc).getSize()
                    : Type.getReturnType(((MethodInsnNode) insn).desc).getSize();
            return Pushed.of(Pushed.OTHER, size);
        }

        @Override
        public void returnOperation(AbstractInsnNode insn, Pushed value, Pushed expected) {
        }

        @Override
        public Pushed merge(Pushed value1, Pushed value2) {
            int size = Math.min(value1.getSize(), value2.getSize());
            int kind = value1.kind == Pushed.NONE ? value2.kind
                    : value2.kind == Pushed.NONE || value1.kind == value2.kind ? value1.kind : Pushed.OTHER;
            return Pushed.of(kind, size);
        }
    }
}
