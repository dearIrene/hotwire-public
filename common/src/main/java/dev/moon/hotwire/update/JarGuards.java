package dev.moon.hotwire.update;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ZipBudget;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiPredicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class JarGuards {
    private static final Logger LOGGER = LoggerFactory.getLogger(JarGuards.class);

    private static final Set<String> CLASS_CATCHES = Set.of("java/lang/Throwable", "java/lang/Error",
            "java/lang/LinkageError", "java/lang/NoClassDefFoundError");
    private static final Set<String> FIELD_CATCHES = Set.of("java/lang/IncompatibleClassChangeError",
            "java/lang/NoSuchFieldError");
    private static final Set<String> METHOD_CATCHES = Set.of("java/lang/IncompatibleClassChangeError",
            "java/lang/NoSuchMethodError");

    private static final Set<String> ON_CLASS = Set.of("getName", "getDeclaredFields", "getDeclaredMethods",
            "getFields", "getMethods", "getDeclaredConstructors", "getConstructors");
    private static final Set<String> ON_MEMBER = Set.of("getDeclaredField", "getField", "getDeclaredMethod",
            "getMethod");

    private static final int REACH = 24;

    private final Set<String> tested = new HashSet<>();
    private final Set<String> bare = new HashSet<>();

    private JarGuards() {
    }

    static BiPredicate<String, @Nullable String> lazily(@Nullable Path jar) {
        Object[] read = new Object[1];
        return (owner, member) -> {
            if (jar == null) {
                return false;
            }
            if (read[0] == null) {
                read[0] = readOrNone(jar);
            }
            boolean excused = read[0] instanceof JarGuards guards && guards.isExcused(owner, member);
            if (excused) {
                LOGGER.info("[Hotwire] {} names {}{}, which would be gone, but tests for it or catches its absence"
                        + " first", jar.getFileName(), owner, member == null ? "" : "." + member);
            }
            return excused;
        };
    }

    private static Object readOrNone(Path jar) {
        try {
            return read(jar);
        } catch (IOException | RuntimeException e) {
            LOGGER.info("[Hotwire] {}'s guards could not be read: {}", jar.getFileName(), e.toString());
            return false;
        }
    }

    static JarGuards read(Path jar) throws IOException {
        JarGuards guards = new JarGuards();
        try (InputStream in = Files.newInputStream(jar)) {
            JarLinks.visitClasses(in, guards::add, 0, new ZipBudget());
        }
        return guards;
    }

    static JarGuards of(byte[]... classes) {
        JarGuards guards = new JarGuards();
        for (byte[] one : classes) {
            guards.add(one);
        }
        return guards;
    }

    boolean isExcused(String owner, @Nullable String member) {
        if (member == null) {
            return this.tested.contains(owner) || !this.bare.contains(owner);
        }
        return this.tested.contains(owner + "." + member.substring(0, member.indexOf(' ')))
                || !this.bare.contains(owner + "." + member);
    }

    private void add(byte[] bytes) {
        ClassNode type = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        if (type.superName != null) {
            this.bare.add(type.superName);
        }
        this.bare.addAll(type.interfaces);
        for (MethodNode method : type.methods) {
            for (TryCatchBlockNode block : method.tryCatchBlocks) {
                if (block.type != null) {
                    this.bare.add(block.type);
                }
            }
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                this.note(method, insn);
            }
        }
    }

    private void note(MethodNode method, AbstractInsnNode insn) {
        switch (insn) {
            case TypeInsnNode named -> this.name(method, insn, named.desc.startsWith("[")
                    ? classOf(Type.getType(named.desc)) : named.desc, null, Set.of());
            case MultiANewArrayInsnNode named -> this.name(method, insn, classOf(Type.getType(named.desc)), null,
                    Set.of());
            case LdcInsnNode constant when constant.cst instanceof Type given ->
                    this.name(method, insn, classOf(given), null, Set.of());
            case FieldInsnNode field -> this.name(method, insn, field.owner, field.name + " " + field.desc,
                    FIELD_CATCHES);
            case MethodInsnNode call -> {
                this.name(method, insn, call.owner, call.name + " " + call.desc, METHOD_CATCHES);
                this.probe(method, call);
            }
            case InvokeDynamicInsnNode dynamic -> {
                this.name(method, insn, dynamic.bsm.getOwner(), dynamic.bsm.getName() + " " + dynamic.bsm.getDesc(),
                        Set.of());
                for (Object argument : dynamic.bsmArgs) {
                    if (argument instanceof Handle handle) {
                        this.name(method, insn, handle.getOwner(), handle.getName() + " " + handle.getDesc(), Set.of());
                    }
                }
            }
            default -> {
            }
        }
    }

    private void name(MethodNode method, AbstractInsnNode insn, @Nullable String owner, @Nullable String member,
            Set<String> memberCatches) {
        if (owner == null || owner.startsWith("[")) {
            return;
        }
        boolean classCaught = isCaught(method, insn, CLASS_CATCHES);
        if (!classCaught) {
            this.bare.add(owner);
        }
        if (member != null && !classCaught && !isCaught(method, insn, memberCatches)) {
            this.bare.add(owner + "." + member);
        }
    }

    private void probe(MethodNode method, MethodInsnNode call) {
        if (!call.owner.equals("java/lang/Class")) {
            return;
        }
        if (call.name.equals("forName")) {
            if (findBack(call, String.class, 3) instanceof String name) {
                this.tested.add(name.replace('.', '/'));
            }
            return;
        }
        if (!isCaught(method, call, null)) {
            return;
        }
        if (ON_CLASS.contains(call.name) && findBack(call, Type.class, 1) instanceof Type owner
                && owner.getSort() == Type.OBJECT) {
            this.tested.add(owner.getInternalName());
        } else if (ON_MEMBER.contains(call.name)) {
            AbstractInsnNode back = previous(call);
            for (int left = REACH; back != null && left > 0; left--, back = previous(back)) {
                if (back instanceof LdcInsnNode name && name.cst instanceof String member
                        && previous(back) instanceof LdcInsnNode owned && owned.cst instanceof Type owner
                        && owner.getSort() == Type.OBJECT) {
                    this.tested.add(owner.getInternalName());
                    this.tested.add(owner.getInternalName() + "." + member);
                    return;
                }
            }
        }
    }

    private static @Nullable Object findBack(AbstractInsnNode from, Class<?> kind, int reach) {
        AbstractInsnNode back = previous(from);
        for (int left = reach; back != null && left > 0; left--, back = previous(back)) {
            if (back instanceof LdcInsnNode constant && kind.isInstance(constant.cst)) {
                return constant.cst;
            }
        }
        return null;
    }

    private static @Nullable AbstractInsnNode previous(AbstractInsnNode from) {
        AbstractInsnNode back = from.getPrevious();
        while (back != null && back.getOpcode() < 0) {
            back = back.getPrevious();
        }
        return back;
    }

    private static boolean isCaught(MethodNode method, AbstractInsnNode insn, @Nullable Set<String> catches) {
        InsnList code = method.instructions;
        int at = code.indexOf(insn);
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            if (code.indexOf(block.start) <= at && at < code.indexOf(block.end)
                    && (catches == null || (block.type != null && (CLASS_CATCHES.contains(block.type)
                    || catches.contains(block.type))))) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String classOf(Type type) {
        Type element = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        return element.getSort() == Type.OBJECT ? element.getInternalName() : null;
    }
}
