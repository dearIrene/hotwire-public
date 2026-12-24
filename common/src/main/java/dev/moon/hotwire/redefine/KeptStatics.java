package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

public final class KeptStatics {
    private static final List<String> HANDING_BACK = List.of("copyOf", "requireNonNull", "unmodifiable");

    private static final Set<String> COPYING = Set.of("<init>", "addAll", "putAll", "containsAll", "removeAll",
            "retainAll");
    private static final List<String> TABLES = List.of("Map", "Set", "List", "Deque", "Queue");
    private static final Set<String> ARRAY_WORK = Set.of("java/util/Arrays.fill", "java/util/Arrays.sort",
            "java/util/Arrays.stream", "java/util/Arrays.toString", "java/util/Arrays.hashCode",
            "java/util/Arrays.copyOf", "java/util/Arrays.copyOfRange", "java/lang/System.arraycopy");

    private static final int LONGEST = 3000;

    private static final int FIELD_ENTRY = 9;

    private static final AbstractInsnNode OUTSIDE = new InsnNode(Opcodes.NOP);

    private KeptStatics() {
    }

    static boolean isTable(Class<?> type) {
        return type.isArray() || Map.class.isAssignableFrom(type) || Collection.class.isAssignableFrom(type);
    }

    public static boolean isKept(byte[] bytes, String owner, String name) {
        if (!isNamed(bytes, owner, name)) {
            return true;
        }
        ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            boolean named = false;
            for (AbstractInsnNode insn : method.instructions) {
                if (isHandleTo(insn, owner, name)) {
                    return false;
                }
                named |= isOf(insn, owner, name);
            }
            if (named && !isKeptIn(node.name, method, owner, name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNamed(byte[] bytes, String owner, String name) {
        ClassReader reader = new ClassReader(bytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int at = 1; at < reader.getItemCount(); at++) {
            int item = reader.getItem(at);
            if (item > 0 && reader.readByte(item - 1) == FIELD_ENTRY
                    && name.equals(reader.readUTF8(reader.getItem(reader.readUnsignedShort(item + 2)), buffer))
                    && owner.equals(reader.readClass(item, buffer))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isKeptIn(String type, MethodNode method, String owner, String name) {
        if (method.instructions.size() > LONGEST) {
            return false;
        }
        Uses uses = new Uses(owner, name);
        try {
            new Analyzer<>(uses).analyzeAndComputeMaxs(type, method);
        } catch (AnalyzerException | RuntimeException e) {
            return false;
        }

        return uses.stored.stream().allMatch(KeptStatics::isMade)
                && uses.taken.stream().noneMatch(one -> uses.stored.contains(one) || isOf(one, owner, name));
    }

    private static boolean isOf(AbstractInsnNode insn, String owner, String name) {
        return insn instanceof FieldInsnNode field && field.name.equals(name) && field.owner.equals(owner);
    }

    private static boolean isHandleTo(AbstractInsnNode insn, String owner, String name) {
        List<Object> constants = insn instanceof InvokeDynamicInsnNode made ? List.of(made.bsmArgs)
                : insn instanceof LdcInsnNode one ? List.of(one.cst) : List.of();

        return constants.stream().anyMatch(one -> one instanceof ConstantDynamic
                || (one instanceof Handle handle && handle.getName().equals(name)
                        && handle.getOwner().equals(owner)));
    }

    private static boolean isMade(AbstractInsnNode insn) {
        if (insn instanceof MethodInsnNode call) {
            return call.getOpcode() == Opcodes.INVOKESTATIC ? isContainer(call.owner)
                    : isStream(call.owner) || (call.owner.endsWith("$Builder") && isContainer(call.owner));
        }
        return switch (insn.getOpcode()) {
            case Opcodes.NEW, Opcodes.NEWARRAY, Opcodes.ANEWARRAY, Opcodes.MULTIANEWARRAY,
                    Opcodes.ACONST_NULL -> true;
            default -> false;
        };
    }

    private static boolean isContainer(String type) {
        return (type.startsWith("java/util/") && !isStream(type) && !type.startsWith("java/util/function/")
                && (!type.startsWith("java/util/concurrent/") || type.contains("Map") || type.contains("CopyOn")))
                || type.startsWith("com/google/common/collect/") || type.startsWith("it/unimi/dsi/fastutil/");
    }

    private static boolean isStream(String type) {
        return type.startsWith("java/util/stream/");
    }

    private static boolean isView(MethodInsnNode call) {
        Type made = Type.getReturnType(call.desc);
        return made.getSort() == Type.OBJECT && (isStream(made.getInternalName())
                || (isContainer(call.owner) && isContainer(made.getInternalName())));
    }

    private static boolean isCopying(MethodInsnNode call) {
        return isContainer(call.owner) && COPYING.contains(call.name) && (!call.name.equals("<init>")
                || TABLES.stream().anyMatch(call.owner::endsWith));
    }

    private static boolean isAny(List<String> starts, String name) {
        return starts.stream().anyMatch(name::startsWith);
    }

    private static final class Uses extends SourceInterpreter {
        private final Set<AbstractInsnNode> taken = new HashSet<>();
        private final Set<AbstractInsnNode> stored = new HashSet<>();
        private final String owner;
        private final String name;

        private Uses(String owner, String name) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.name = name;
        }

        @Override
        public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return new SourceValue(type.getSize(), OUTSIDE);
        }

        @Override
        public SourceValue newExceptionValue(TryCatchBlockNode block,
                Frame<SourceValue> handler, Type exception) {
            return new SourceValue(1, OUTSIDE);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) {
            return value;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
            switch (insn.getOpcode()) {
                case Opcodes.CHECKCAST -> {
                    return value;
                }
                case Opcodes.PUTSTATIC -> (isOf(insn, this.owner, this.name) ? this.stored : this.taken)
                        .addAll(value.insns);
                case Opcodes.ARETURN, Opcodes.ATHROW -> this.taken.addAll(value.insns);
                default -> {
                }
            }
            return super.unaryOperation(insn, value);
        }

        @Override
        public SourceValue binaryOperation(AbstractInsnNode insn, SourceValue one, SourceValue other) {
            if (insn.getOpcode() == Opcodes.PUTFIELD) {
                this.taken.addAll(other.insns);
            }
            return super.binaryOperation(insn, one, other);
        }

        @Override
        public @Nullable SourceValue ternaryOperation(AbstractInsnNode insn, SourceValue array, SourceValue at,
                SourceValue value) {
            if (insn.getOpcode() == Opcodes.AASTORE) {
                this.taken.addAll(value.insns);
            }
            return super.ternaryOperation(insn, array, at, value);
        }

        @Override
        public SourceValue naryOperation(AbstractInsnNode insn, List<? extends SourceValue> values) {
            SourceValue made = super.naryOperation(insn, values);
            int kept = 0;
            boolean holds = false;
            if (insn instanceof MethodInsnNode call) {
                if (ARRAY_WORK.contains(call.owner + "." + call.name)) {
                    kept = call.name.equals("fill") ? 1 : values.size();
                    holds = isView(call);
                } else if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                    holds = isContainer(call.owner) && isAny(HANDING_BACK, call.name);
                    kept = holds ? 1 : 0;
                } else if (call.owner.startsWith("[") || isStream(call.owner) || isContainer(call.owner)) {
                    kept = isCopying(call) ? values.size() : 1;
                    holds = isView(call);
                }
            }
            if (holds && !values.isEmpty()) {
                Set<AbstractInsnNode> either = new HashSet<>(made.insns);
                either.addAll(values.getFirst().insns);
                made = new SourceValue(made.size, either);
            }
            for (int at = kept; at < values.size(); at++) {
                this.taken.addAll(values.get(at).insns);
            }
            return made;
        }
    }
}
