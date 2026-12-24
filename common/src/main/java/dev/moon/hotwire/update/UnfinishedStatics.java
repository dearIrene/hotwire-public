package dev.moon.hotwire.update;

import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

final class UnfinishedStatics {
    private static final int LONGEST = 20_000;
    private static final int MOST_STEPS = 200;

    private final MethodNode setup;
    private final Frame<SourceValue>[] frames;

    private UnfinishedStatics(MethodNode setup, Frame<SourceValue>[] frames) {
        this.setup = setup;
        this.frames = frames;
    }

    static boolean hasAny(ClassNode was, ClassNode now) {
        Set<String> had = new HashSet<>();
        was.fields.forEach(field -> had.add(field.name + field.desc));
        Set<String> gained = new HashSet<>();
        now.fields.forEach(field -> {
            if ((field.access & Opcodes.ACC_STATIC) != 0 && field.desc.length() > 1
                    && !had.contains(field.name + field.desc)) {
                gained.add(field.name + field.desc);
            }
        });
        for (MethodNode method : now.methods) {
            if (!gained.isEmpty() && method.name.equals("<clinit>")) {
                if (method.instructions.size() > LONGEST) {
                    return stores(method, now.name, gained);
                }
                try {
                    return new UnfinishedStatics(method, new Analyzer<>(new SourceInterpreter())
                            .analyze(now.name, method)).goesOnWithOne(now.name, gained);
                } catch (AnalyzerException | RuntimeException e) {
                    return stores(method, now.name, gained);
                }
            }
        }
        return false;
    }

    private static boolean stores(MethodNode setup, String owner, Set<String> gained) {
        for (AbstractInsnNode insn : setup.instructions) {
            if (insn instanceof FieldInsnNode store && store.getOpcode() == Opcodes.PUTSTATIC
                    && store.owner.equals(owner) && gained.contains(store.name + store.desc)) {
                return true;
            }
        }
        return false;
    }

    private boolean goesOnWithOne(String owner, Set<String> gained) {
        for (AbstractInsnNode insn : this.setup.instructions) {
            if (insn instanceof FieldInsnNode store && store.getOpcode() == Opcodes.PUTSTATIC
                    && store.owner.equals(owner) && gained.contains(store.name + store.desc)
                    && this.frames[this.setup.instructions.indexOf(store)] != null && this.goesOnWith(store)) {
                return true;
            }
        }
        return false;
    }

    private boolean goesOnWith(FieldInsnNode store) {
        Set<String> making = new HashSet<>();
        Object source = this.findSource(this.findOperand(store, 0), making);
        for (AbstractInsnNode at = store.getNext(); at != null; at = at.getNext()) {
            if (!(at instanceof MethodInsnNode call) || this.frames[this.setup.instructions.indexOf(at)] == null) {
                continue;
            }
            int arguments = Type.getArgumentTypes(call.desc).length;
            boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;

            if (!isStatic && arguments == 0 && !making.isEmpty() && source != null
                    && !making.contains(call.name + call.desc) && !call.owner.startsWith("java/")
                    && !isNumber(Type.getReturnType(call.desc))
                    && source.equals(this.findSource(this.findOperand(call, 0), new HashSet<>()))) {
                return true;
            }

            if (call.name.equals("<init>") || !isStatement(call) || isLog(call.owner)
                    || call.owner.equals("java/util/Objects")) {
                continue;
            }
            for (int down = 0; down < arguments + (isStatic ? 0 : 1); down++) {
                Set<String> asked = new HashSet<>();
                if (nameOf(store).equals(this.findSource(this.findOperand(call, down), asked)) && asked.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    private @Nullable Object findSource(@Nullable SourceValue value, Set<String> calls) {
        SourceValue at = value;
        for (int steps = 0; steps < MOST_STEPS; steps++) {
            if (at == null || at.insns.size() != 1) {
                return null;
            }
            AbstractInsnNode insn = at.insns.iterator().next();
            Frame<SourceValue> frame = this.frames[this.setup.instructions.indexOf(insn)];
            switch (insn.getOpcode()) {
                case Opcodes.ALOAD -> at = frame.getLocal(((VarInsnNode) insn).var);
                case Opcodes.ASTORE, Opcodes.CHECKCAST, Opcodes.DUP -> at = this.findOperand(insn, 0);
                case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKEINTERFACE -> {
                    MethodInsnNode call = (MethodInsnNode) insn;
                    calls.add(call.name + call.desc);
                    at = this.findOperand(call, Type.getArgumentTypes(call.desc).length);
                }
                case Opcodes.GETSTATIC -> {
                    return nameOf((FieldInsnNode) insn);
                }
                default -> {
                    return insn;
                }
            }
        }
        return null;
    }

    private @Nullable SourceValue findOperand(AbstractInsnNode insn, int down) {
        Frame<SourceValue> frame = this.frames[this.setup.instructions.indexOf(insn)];
        int at = frame.getStackSize() - 1 - down;
        return at < 0 ? null : frame.getStack(at);
    }

    private static String nameOf(FieldInsnNode field) {
        return field.owner + "." + field.name + field.desc;
    }

    private static boolean isNumber(Type type) {
        return type.getSort() >= Type.BOOLEAN && type.getSort() <= Type.DOUBLE;
    }

    private static boolean isStatement(MethodInsnNode call) {
        AbstractInsnNode next = call.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return call.desc.endsWith(")V") || (next != null
                && (next.getOpcode() == Opcodes.POP || next.getOpcode() == Opcodes.POP2));
    }

    private static boolean isLog(String type) {
        return type.endsWith("Logger");
    }
}
