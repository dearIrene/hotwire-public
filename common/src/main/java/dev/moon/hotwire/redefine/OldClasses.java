package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.RecordComponentNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

public final class OldClasses {
    private OldClasses() {
    }

    public static byte[] raiseIfNeeded(byte[] bytes, @Nullable ClassLoader loader) {
        ClassReader reader = new ClassReader(bytes);

        if (reader.readUnsignedShort(6) >= Opcodes.V1_7) {
            return bytes;
        }
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        if (!usesJava7(node) && !needsJava5(node)) {
            return bytes;
        }
        return write(node, 0, null, ClassWriter.COMPUTE_MAXS, name -> readFrom(loader, name));
    }

    static byte[] frameForRedefinition(byte[] bytes, @Nullable ClassLoader loader) {
        try {
            ClassReader reader = new ClassReader(bytes);

            if (reader.readUnsignedShort(6) < Opcodes.V1_6
                    || (!"java/lang/Record".equals(reader.getSuperName()) && hasFrames(reader))) {
                return bytes;
            }
            ClassNode node = new ClassNode();
            reader.accept(node, 0);
            boolean dropped = dropComponentTypes(node);
            if (!lacksFrames(node) || usesJsr(node)) {
                if (!dropped) {
                    return bytes;
                }
                ClassWriter same = new ClassWriter(reader, 0);
                node.accept(same);
                return same.toByteArray();
            }
            if ((node.version & 0xFFFF) < Opcodes.V1_7) {
                node.version = Opcodes.V1_7;
            }
            ClassWriter writer = new FrameWriter(reader, name -> readFrom(loader, name));
            node.accept(writer);
            return writer.toByteArray();
        } catch (RuntimeException e) {
            return bytes;
        }
    }

    static boolean dropComponentTypes(ClassNode node) {
        boolean dropped = false;
        if (node.recordComponents != null) {
            for (RecordComponentNode component : node.recordComponents) {
                dropped |= component.visibleTypeAnnotations != null || component.invisibleTypeAnnotations != null;
                component.visibleTypeAnnotations = null;
                component.invisibleTypeAnnotations = null;
            }
        }
        return dropped;
    }

    private static boolean hasFrames(ClassReader reader) {
        char[] buffer = new char[reader.getMaxStringLength()];

        int at = reader.header + 8 + 2 * reader.readUnsignedShort(reader.header + 6);
        for (boolean methods : new boolean[] {false, true}) {
            int members = reader.readUnsignedShort(at);
            at += 2;
            for (; members > 0; members--) {
                int attributes = reader.readUnsignedShort(at + 6);
                at += 8;
                for (; attributes > 0; attributes--) {
                    if (methods && "Code".equals(reader.readUTF8(at, buffer)) && hasFrames(reader, at + 6, buffer)) {
                        return true;
                    }
                    at += 6 + reader.readInt(at + 2);
                }
            }
        }
        return false;
    }

    private static boolean hasFrames(ClassReader reader, int code, char[] buffer) {
        int at = code + 8 + reader.readInt(code + 4);
        at += 2 + 8 * reader.readUnsignedShort(at);
        int attributes = reader.readUnsignedShort(at);
        at += 2;
        for (; attributes > 0; attributes--) {
            if ("StackMapTable".equals(reader.readUTF8(at, buffer))) {
                return true;
            }
            at += 6 + reader.readInt(at + 2);
        }
        return false;
    }

    private static boolean lacksFrames(ClassNode node) {
        boolean needs = false;
        for (MethodNode method : node.methods) {
            needs |= !method.tryCatchBlocks.isEmpty();
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FrameNode) {
                    return false;
                }
                needs |= insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode
                        || insn instanceof LookupSwitchInsnNode;
            }
        }
        return needs;
    }

    private static byte @Nullable [] readFrom(@Nullable ClassLoader loader, String name) {
        if (loader == null) {
            return null;
        }
        try (InputStream in = loader.getResourceAsStream(name + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    static byte[] write(ClassNode node, int newest, @Nullable ClassReader pool, int flags,
            Function<String, byte @Nullable []> classBytes) {
        int own = node.version & 0xFFFF;
        int version = Math.max(own, newest & 0xFFFF);
        if (version < Opcodes.V1_7 && usesJava7(node)) {
            version = Opcodes.V1_7;
        } else if (version < Opcodes.V1_5 && needsJava5(node)) {
            version = Opcodes.V1_5;
        }
        if (own < Opcodes.V1_6 && version == Opcodes.V1_6) {
            version = usesJsr(node) ? Opcodes.V1_5 : Opcodes.V1_7;
        }

        boolean framesAnew = version >= Opcodes.V1_7 && (own < Opcodes.V1_7
                || ((flags & ClassWriter.COMPUTE_FRAMES) == 0 && hasMethodLackingFrames(node)));
        node.version = version == own ? node.version : version;
        if (version < Opcodes.V1_6) {
            node.methods.forEach(OldClasses::dropFrames);
        }
        ClassWriter writer = framesAnew ? new FrameWriter(pool, classBytes)
                : pool == null ? new ClassWriter(flags) : new ClassWriter(pool, flags);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean hasMethodLackingFrames(ClassNode node) {
        for (MethodNode method : node.methods) {
            boolean needs = !method.tryCatchBlocks.isEmpty();
            boolean has = false;
            for (AbstractInsnNode insn : method.instructions) {
                has |= insn instanceof FrameNode;
                needs |= insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode
                        || insn instanceof LookupSwitchInsnNode;
            }
            if (needs && !has) {
                return true;
            }
        }
        return false;
    }

    private static boolean usesJsr(ClassNode node) {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() == Opcodes.JSR || insn.getOpcode() == Opcodes.RET) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean usesJava7(ClassNode node) {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof InvokeDynamicInsnNode) {
                    return true;
                }
                if (insn instanceof LdcInsnNode ldc && (ldc.cst instanceof Handle
                        || (ldc.cst instanceof Type type && type.getSort() == Type.METHOD))) {
                    return true;
                }
                if (insn instanceof MethodInsnNode call && (call.owner.equals("java/lang/invoke/MethodHandle")
                        || call.owner.equals("java/lang/invoke/VarHandle"))) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean needsJava5(ClassNode node) {
        if ((node.version & 0xFFFF) >= Opcodes.V1_5) {
            return false;
        }
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type type
                        && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void dropFrames(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (insn instanceof FrameNode) {
                method.instructions.remove(insn);
            }
        }
    }

    private static final class FrameWriter extends ClassWriter {
        private static final String OBJECT = "java/lang/Object";
        private final Function<String, byte @Nullable []> classBytes;

        FrameWriter(@Nullable ClassReader pool, Function<String, byte @Nullable []> classBytes) {
            super(pool, COMPUTE_FRAMES);
            this.classBytes = classBytes;
        }

        @Override
        protected String getCommonSuperClass(String first, String second) {
            List<String> above = this.findChain(first);
            if (above.contains(second)) {
                return second;
            }
            List<String> other = this.findChain(second);
            if (other.contains(first)) {
                return first;
            }
            if (this.isInterface(first) || this.isInterface(second)) {
                return OBJECT;
            }
            for (String parent : above) {
                if (other.contains(parent)) {
                    return parent;
                }
            }
            return OBJECT;
        }

        private List<String> findChain(String name) {
            List<String> chain = new ArrayList<>();
            for (String at = name; at != null && !chain.contains(at); at = this.findParent(at)) {
                chain.add(at);
            }
            return chain;
        }

        private @Nullable String findParent(String name) {
            if (name.equals(OBJECT)) {
                return null;
            }
            byte[] bytes = this.read(name);
            String parent = bytes == null ? null : ClassHeader.of(bytes).superName();
            return parent == null ? OBJECT : parent;
        }

        private boolean isInterface(String name) {
            byte[] bytes = this.read(name);
            return bytes != null && (ClassHeader.of(bytes).access() & Opcodes.ACC_INTERFACE) != 0;
        }

        private byte @Nullable [] read(String name) {
            byte[] given = this.classBytes.apply(name);
            if (given != null) {
                return given;
            }
            for (ClassLoader loader : new ClassLoader[] {OldClasses.class.getClassLoader(),
                    ClassLoader.getSystemClassLoader()}) {
                try (InputStream in = loader.getResourceAsStream(name + ".class")) {
                    if (in != null) {
                        return in.readAllBytes();
                    }
                } catch (IOException e) {
                    return null;
                }
            }
            return null;
        }
    }
}
