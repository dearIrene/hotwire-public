package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

public final class StaticRecomputation {
    private StaticRecomputation() {
    }

    public static Set<String> findMethodsHandingOn(byte[] bytes, Set<String> names) {
        ClassNode node = RetainedInitializers.read(bytes);
        Set<String> found = new HashSet<>();
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_STATIC) == 0 || method.name.startsWith("<")
                    || method.desc.endsWith(")V")) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                String named = insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                        ? field.owner + "." + field.name
                        : insn instanceof MethodInsnNode call ? call.owner + "." + call.name : null;
                if (named != null && names.contains(named)) {
                    found.add(node.name + "." + method.name);
                    break;
                }
            }
        }
        return found;
    }

    public static List<String> findMadeWith(byte[] launched, String mod) {
        String merged = "$" + mod + "$";
        if (!isSetUpCalling(launched, merged)) {
            return List.of();
        }
        ClassNode node = RetainedInitializers.read(launched);
        List<String> stored = findStored(node);
        List<String> made = new ArrayList<>();
        for (String key : stored) {
            InsnList slice = FieldInitializers.findStaticSlices(node.name, node, Set.of(key)).get(key);
            if (slice != null && (calls(slice, merged) || reads(slice, node.name, made))) {
                made.add(key);
            }
        }
        return made;
    }

    public static List<String> findCachesBuiltFrom(byte[] running, String field) {
        ClassNode node = ClassNodes.read(running, ClassReader.SKIP_FRAMES);
        return findCachesFilledBy(node, findReaders(node, field), field);
    }

    public static List<String> findCachesMadeThrough(byte[] bytes, String mod) {
        ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_FRAMES);
        String merged = "$" + mod + "$";
        Set<String> through = new HashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if ((insn instanceof MethodInsnNode call && call.name.contains(merged))
                        || (insn instanceof InvokeDynamicInsnNode made && (made.name.contains(merged)
                                || Arrays.toString(made.bsmArgs).contains(merged)))) {
                    through.add(method.name + method.desc);
                }
            }
        }
        return through.isEmpty() ? List.of() : findCachesFilledBy(node, through, "");
    }

    private static Set<String> findReaders(ClassNode node, String field) {
        Set<String> readers = new HashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode get && get.getOpcode() == Opcodes.GETSTATIC
                        && get.owner.equals(node.name) && get.name.equals(field)) {
                    readers.add(method.name + method.desc);
                }
            }
        }
        return readers;
    }

    private static List<String> findCachesFilledBy(ClassNode node, Set<String> readers, String field) {
        List<String> caches = new ArrayList<>();
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                continue;
            }
            Set<String> gotten = new HashSet<>();
            Set<String> put = new HashSet<>();
            boolean tests = false;
            boolean lambdaReads = false;

            boolean ofTwo = false;
            boolean mapLoaded = false;
            String last = null;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode get && get.getOpcode() == Opcodes.GETSTATIC
                        && get.owner.equals(node.name) && !get.name.equals(field)) {
                    boolean ofMap = get.desc.contains("Map");
                    ofTwo |= mapLoaded && ofMap;
                    mapLoaded |= ofMap;
                    last = get.name;
                } else if (insn instanceof MethodInsnNode call && last != null && call.owner.contains("Map")) {
                    if (call.name.equals("get")) {
                        gotten.add(last);
                    } else if (call.name.equals("put") || call.name.equals("putIfAbsent")) {
                        put.add(last);
                    } else if (lambdaReads && !ofTwo && call.name.startsWith("compute") && call.name.contains("IfAbsent")
                            && !caches.contains(last)) {
                        caches.add(last);
                    }
                    last = null;
                    lambdaReads = false;
                    ofTwo = false;
                    mapLoaded = false;
                } else if (insn instanceof InvokeDynamicInsnNode made) {
                    lambdaReads = findLambda(node, made).anyMatch(body -> readsThrough(node.name, body, readers));
                } else if (insn.getOpcode() == Opcodes.IFNULL || insn.getOpcode() == Opcodes.IFNONNULL) {
                    tests = true;
                }
            }
            if (!tests || !readsThrough(node.name, method, readers)) {
                continue;
            }
            for (String name : gotten) {
                if (put.contains(name) && !caches.contains(name)) {
                    caches.add(name);
                }
            }
        }
        return caches;
    }

    private static Stream<MethodNode> findLambda(ClassNode node, InvokeDynamicInsnNode made) {
        return Arrays.stream(made.bsmArgs).filter(Handle.class::isInstance).map(Handle.class::cast)
                .filter(run -> run.getOwner().equals(node.name))
                .flatMap(run -> node.methods.stream().filter(method -> method.name.equals(run.getName())
                        && method.desc.equals(run.getDesc())));
    }

    private static boolean readsThrough(String owner, MethodNode method, Set<String> readers) {
        if (readers.contains(method.name + method.desc)) {
            return true;
        }
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(owner)
                    && readers.contains(call.name + call.desc)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> findOverwrittenBy(byte[] launched, String mod) {
        String merged = "$" + mod + "$";
        if (!isSetUpCalling(launched, merged)) {
            return List.of();
        }
        ClassNode node = RetainedInitializers.read(launched);
        List<String> stored = findStored(node);
        Set<String> called = new HashSet<>();
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)
                            && call.name.contains(merged)) {
                        called.add(call.name + call.desc);
                    }
                }
            }
        }
        List<String> overwritten = new ArrayList<>();
        for (MethodNode method : node.methods) {
            if (!called.contains(method.name + method.desc)) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                        && put.owner.equals(node.name) && stored.contains(put.name + put.desc)
                        && !overwritten.contains(put.name + put.desc)) {
                    overwritten.add(put.name + put.desc);
                }
            }
        }
        return overwritten;
    }

    static boolean isSetUpCalling(byte[] launched, String merged) {
        boolean[] found = {false};
        new ClassReader(launched).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                return !name.equals("<clinit>") ? null : new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String calledDescriptor,
                            boolean isInterface) {
                        found[0] |= called.contains(merged);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String called, String calledDescriptor, Handle bootstrap,
                            Object... arguments) {
                        found[0] |= called.contains(merged);
                        for (Object argument : arguments) {
                            found[0] |= argument instanceof Handle handle && handle.getName().contains(merged);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    static List<String> findStored(ClassNode node) {
        MethodNode setup = null;
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                setup = method;
            }
        }
        List<String> stored = new ArrayList<>();
        for (AbstractInsnNode insn : setup == null ? new InsnList() : setup.instructions) {
            if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC && put.owner.equals(node.name)
                    && !stored.contains(put.name + put.desc)) {
                stored.add(put.name + put.desc);
            }
        }
        return stored;
    }

    private static boolean calls(InsnList slice, String merged) {
        for (AbstractInsnNode insn : slice) {
            if (insn instanceof MethodInsnNode call && call.name.contains(merged)) {
                return true;
            }

            if (insn instanceof InvokeDynamicInsnNode dynamic) {
                if (dynamic.name.contains(merged)) {
                    return true;
                }
                for (Object argument : dynamic.bsmArgs) {
                    if (argument instanceof Handle handle && handle.getName().contains(merged)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean reads(InsnList slice, String owner, List<String> made) {
        for (AbstractInsnNode insn : slice) {
            if (insn instanceof FieldInsnNode get && get.getOpcode() == Opcodes.GETSTATIC && get.owner.equals(owner)
                    && made.contains(get.name + get.desc)) {
                return true;
            }
        }
        return false;
    }
}
