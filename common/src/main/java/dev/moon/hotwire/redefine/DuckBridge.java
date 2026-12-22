package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

public final class DuckBridge {
    private static final String BOOTSTRAP = "Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
            + "Ljava/lang/invoke/MethodType;";
    private static final Handle IS_INSTANCE = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkIsInstance",
            "(" + BOOTSTRAP + "Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false);
    private static final Handle CAST = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkCast",
            "(" + BOOTSTRAP + "Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false);
    static final Handle DUCK = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkDuck",
            "(" + BOOTSTRAP + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;",
            false);
    static final Handle MOVED = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkMoved",
            "(" + BOOTSTRAP + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/invoke/CallSite;",
            false);
    private static final Handle MOVED_SUPER = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkMovedSuper",
            "(" + BOOTSTRAP + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;",
            false);
    static final Handle MOVED_LAMBDA = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkMovedLambda",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/invoke/MethodType;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)"
                    + "Ljava/lang/invoke/CallSite;", false);
    private static final Handle DUCK_LAMBDA = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkDuckLambda",
            "(" + BOOTSTRAP + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;"
                    + "Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);

    private DuckBridge() {
    }

    public static boolean names(byte[] classBytes, Set<String> ducks) {
        return names(classBytes, ducks, Linker.getMoved());
    }

    public static boolean names(byte[] classBytes, Set<String> ducks, Set<String> moved) {
        if (ducks.isEmpty() && moved.isEmpty()) {
            return false;
        }
        ClassReader reader = new ClassReader(classBytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset <= 0) {
                continue;
            }
            int tag = reader.readByte(offset - 1);
            if (tag == 7) {
                String named = reader.readUTF8(offset, buffer);
                if (ducks.contains(named) || (named.startsWith("[") && namesAny(named, ducks))) {
                    return true;
                }
            }

            if ((tag == 10 || tag == 11) && !moved.isEmpty()) {
                int member = reader.getItem(reader.readUnsignedShort(offset + 2));
                String name = reader.readUTF8(member, buffer);
                String descriptor = reader.readUTF8(member + 2, buffer);
                String method = name + descriptor;
                if ((moved.contains(method) || Linker.isMovedRenumbered(name, descriptor))
                        && canReach(reader.readClass(offset, buffer), method)) {
                    return true;
                }
            }

            if (tag == 16 && !ducks.isEmpty() && namesAny(reader.readUTF8(offset, buffer), ducks)) {
                return true;
            }
        }
        return false;
    }

    private static boolean namesAny(String descriptor, Set<String> classes) {
        for (int from = descriptor.indexOf('L'); from >= 0; from = descriptor.indexOf('L', from + 1)) {
            int end = descriptor.indexOf(';', from);
            if (end < 0) {
                return false;
            }
            if (classes.contains(descriptor.substring(from + 1, end))) {
                return true;
            }
            from = end;
        }
        return false;
    }

    public static byte[] rewrite(byte[] classBytes, Set<String> ducks) {
        return rewrite(classBytes, ducks, Linker.getMoved());
    }

    static byte[] rewrite(byte[] classBytes, Set<String> ducks, Set<String> moved) {
        if (!names(classBytes, ducks, moved)) {
            return classBytes;
        }
        ClassNode node = ClassNodes.read(classBytes, 0);
        if (ducks.contains(node.name)) {
            return rewriteDuck(node, ducks, moved);
        }
        return rewrite(node, ducks, moved) ? write(node, 0) : classBytes;
    }

    static boolean rewrite(ClassNode node, Set<String> ducks) {
        return rewrite(node, ducks, Linker.getMoved());
    }

    public static byte[] bridgeInstructions(byte[] classBytes, Set<String> ducks) {
        if (!names(classBytes, ducks)) {
            return classBytes;
        }
        ClassNode node = ClassNodes.read(classBytes, 0);
        if (!raiseForInvokeDynamic(node)) {
            return classBytes;
        }
        if (ducks.contains(node.name)) {
            return rewriteDuck(node, ducks, Linker.getMoved());
        }

        if (!rewrite(node, ducks)) {
            return classBytes;
        }
        AccessBridge.eraseSites(node, Linker.getOpenings());
        return write(node, 0);
    }

    static boolean raiseForInvokeDynamic(ClassNode node) {
        if ((node.version & 0xFFFF) >= Opcodes.V1_7) {
            return true;
        }
        if ((node.version & 0xFFFF) < Opcodes.V1_6) {
            return false;
        }
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() == Opcodes.JSR || insn.getOpcode() == Opcodes.RET) {
                    return false;
                }
            }
        }
        node.version = Opcodes.V1_8;
        return true;
    }

    private static byte[] rewriteDuck(ClassNode node, Set<String> ducks, Set<String> moved) {
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_STATIC) != 0) {
                rewrite(node.name, method, ducks, moved);
            }
        }
        return write(node, 0);
    }

    static boolean rewrite(ClassNode node, Set<String> ducks, Set<String> moved) {
        boolean changed = false;
        for (MethodNode method : node.methods) {
            changed |= rewrite(node.name, method, ducks, moved);
        }
        return changed;
    }

    private static boolean rewrite(String self, MethodNode method, Set<String> ducks, Set<String> moved) {
        boolean changed = false;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            changed |= rewriteOne(self, method, insn, ducks, moved);
        }
        return changed;
    }

    private static boolean rewriteOne(String self, MethodNode method, AbstractInsnNode insn, Set<String> ducks,
            Set<String> moved) {
        return switch (insn) {
            case TypeInsnNode type when ducks.contains(type.desc) -> {
                if (type.getOpcode() == Opcodes.INSTANCEOF) {
                    method.instructions.set(insn, new InvokeDynamicInsnNode("isInstance",
                            "(Ljava/lang/Object;)Z", IS_INSTANCE, type.desc));
                    yield true;
                }
                if (type.getOpcode() == Opcodes.CHECKCAST) {
                    method.instructions.set(insn, new InvokeDynamicInsnNode("cast",
                            "(Ljava/lang/Object;)Ljava/lang/Object;", CAST, type.desc));
                    yield true;
                }
                if (type.getOpcode() == Opcodes.ANEWARRAY) {
                    type.desc = "java/lang/Object";
                    yield true;
                }
                yield false;
            }

            case TypeInsnNode type when type.getOpcode() != Opcodes.INSTANCEOF && type.desc.startsWith("[")
                    && namesAny(type.desc, ducks) -> {
                type.desc = makeObjectArray(type.desc);
                yield true;
            }
            case MultiANewArrayInsnNode array when namesAny(array.desc, ducks) -> {
                array.desc = makeObjectArray(array.desc);
                yield true;
            }
            case MethodInsnNode call when call.getOpcode() == Opcodes.INVOKEINTERFACE && ducks.contains(call.owner) -> {
                method.instructions.set(insn, new InvokeDynamicInsnNode(call.name,
                        "(Ljava/lang/Object;" + call.desc.substring(1), DUCK, call.owner, call.name, call.desc));
                yield true;
            }
            case InvokeDynamicInsnNode site when SwitchSites.rewrite(site, ducks::contains) -> true;

            case InvokeDynamicInsnNode lambda when isMovedLambda(self, lambda, moved) -> {
                Handle target = (Handle) lambda.bsmArgs[1];
                method.instructions.set(insn, new InvokeDynamicInsnNode(lambda.name, lambda.desc, MOVED_LAMBDA,
                        lambda.bsmArgs[0], target.getOwner(), target.getName(), target.getDesc(),
                        target.getTag() == Opcodes.H_INVOKESTATIC ? 1 : 0));
                yield true;
            }
            case InvokeDynamicInsnNode lambda when isDuckLambda(lambda, ducks) -> {
                lambda.bsm = DUCK_LAMBDA;
                yield true;
            }

            case MethodInsnNode call when !self.equals(call.owner) && call.getOpcode() == Opcodes.INVOKESPECIAL
                    && !call.name.equals("<init>") && moved.contains(call.name + call.desc)
                    && canReach(call.owner, call.name + call.desc) -> {
                method.instructions.set(insn, new InvokeDynamicInsnNode(call.name,
                        "(L" + self + ";" + call.desc.substring(1), MOVED_SUPER, call.owner, call.name, call.desc));
                yield true;
            }
            case MethodInsnNode call when !self.equals(call.owner)
                    && (call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKESTATIC
                    || call.getOpcode() == Opcodes.INVOKEINTERFACE)
                    && (moved.contains(call.name + call.desc) || Linker.isMovedRenumbered(call.name, call.desc))
                    && canReach(call.owner, call.name + call.desc) -> {
                method.instructions.set(insn, makeMovedCall(call));
                yield true;
            }
            default -> false;
        };
    }

    private static String makeObjectArray(String array) {
        return array.substring(0, array.lastIndexOf('[') + 1) + "Ljava/lang/Object;";
    }

    static boolean canReach(String owner, String method) {
        return owner.startsWith("java/") ? canReach(owner, method, Linker.getMovedByTarget()) : isFound(owner);
    }

    private static boolean isFound(String owner) {
        ClassLoader loader = DuckBridge.class.getClassLoader();
        return loader == null || loader.getResource(owner + ".class") != null;
    }

    static boolean canReach(String owner, String method, Map<Class<?>, Set<String>> movedByTarget) {
        if (!owner.startsWith("java/")) {
            return true;
        }
        Class<?> type;
        try {
            type = Class.forName(owner.replace('/', '.'), false, null);
        } catch (ClassNotFoundException | LinkageError e) {
            return true;
        }
        boolean inSidecar = false;
        for (Map.Entry<Class<?>, Set<String>> target : movedByTarget.entrySet()) {
            if (target.getValue().contains(method)) {
                inSidecar = true;
                if (type.isAssignableFrom(target.getKey())) {
                    return true;
                }
            }
        }
        return !inSidecar;
    }

    static InvokeDynamicInsnNode makeMovedCall(MethodInsnNode call) {
        boolean isStatic = call.getOpcode() == Opcodes.INVOKESTATIC;
        String shape = isStatic ? call.desc : "(Ljava/lang/Object;" + call.desc.substring(1);
        return new InvokeDynamicInsnNode(call.name, shape, MOVED, call.owner, call.name, call.desc, isStatic ? 1 : 0);
    }

    static void rewriteInheritedMoved(ClassNode node, String self, Set<String> moved, Set<String> notMoved) {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(self)
                        && (call.getOpcode() == Opcodes.INVOKEVIRTUAL || call.getOpcode() == Opcodes.INVOKESTATIC)
                        && moved.contains(call.name + call.desc) && !notMoved.contains(call.name + call.desc)) {
                    method.instructions.set(call, makeMovedCall(call));
                }
            }
        }
    }

    private static boolean isMovedLambda(String self, InvokeDynamicInsnNode lambda, Set<String> moved) {
        if (!LambdaSites.isFactory(lambda.bsm) || lambda.bsmArgs.length != 3
                || !(lambda.bsmArgs[1] instanceof Handle target) || target.getOwner().equals(self)) {
            return false;
        }
        int kind = target.getTag();
        return (kind == Opcodes.H_INVOKEVIRTUAL || kind == Opcodes.H_INVOKEINTERFACE || kind == Opcodes.H_INVOKESTATIC)
                && moved.contains(target.getName() + target.getDesc());
    }

    private static boolean isDuckLambda(InvokeDynamicInsnNode lambda, Set<String> ducks) {
        if (!LambdaSites.isFactory(lambda.bsm) || lambda.bsmArgs.length < 3
                || !(lambda.bsmArgs[1] instanceof Handle target) || !(lambda.bsmArgs[2] instanceof Type instantiated)) {
            return false;
        }
        if (ducks.contains(target.getOwner())) {
            return true;
        }

        for (String duck : ducks) {
            String named = "L" + duck + ";";
            if (instantiated.getDescriptor().contains(named) || target.getDesc().contains(named)) {
                return true;
            }
        }
        return false;
    }

    static byte[] write(ClassNode node, int flags) {
        ClassWriter writer = new ClassWriter(flags);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static Set<String> findDroppedFields(byte[] current, byte[] jar) {
        Set<String> dropped = fieldsOf(jar);
        dropped.removeAll(fieldsOf(current));
        return dropped;
    }

    private static Set<String> fieldsOf(byte[] bytes) {
        Set<String> fields = new HashSet<>();
        for (FieldNode field : ClassNodes.read(bytes, ClassReader.SKIP_CODE).fields) {
            fields.add(field.name + " " + field.desc);
        }
        return fields;
    }

    static void eraseFields(ClassNode holder, Set<String> ducks) {
        for (FieldNode field : holder.fields) {
            if (isDuckType(field.desc, ducks)) {
                field.desc = "Ljava/lang/Object;";
                field.signature = null;
            }
        }
        for (MethodNode method : holder.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode access && access.owner.equals(holder.name)
                        && isDuckType(access.desc, ducks)) {
                    access.desc = "Ljava/lang/Object;";
                }
            }
        }
    }

    private static boolean isDuckType(String descriptor, Set<String> ducks) {
        return descriptor.startsWith("L") && descriptor.endsWith(";")
                && ducks.contains(descriptor.substring(1, descriptor.length() - 1));
    }
}
