package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.PoolStarts;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

public final class ReflectionBridge {
    private static final String CLASS = "java/lang/Class";
    private static final String METHOD = "java/lang/reflect/Method";
    private static final String FIELD = "java/lang/reflect/Field";
    private static final String LOOKUP = "java/lang/invoke/MethodHandles$Lookup";
    private static final String BRIDGE = Type.getInternalName(SidecarReflection.class);

    static final Map<String, String> CALLS = Map.ofEntries(
            Map.entry(CLASS + ".getDeclaredMethod", "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;)"
                    + "Ljava/lang/reflect/Method;"),
            Map.entry(CLASS + ".getMethod", "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;)"
                    + "Ljava/lang/reflect/Method;"),
            Map.entry(CLASS + ".getDeclaredMethods", "(Ljava/lang/Class;)[Ljava/lang/reflect/Method;"),
            Map.entry(CLASS + ".getMethods", "(Ljava/lang/Class;)[Ljava/lang/reflect/Method;"),
            Map.entry(CLASS + ".getDeclaredField", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;"),
            Map.entry(CLASS + ".getField", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;"),
            Map.entry(CLASS + ".getDeclaredFields", "(Ljava/lang/Class;)[Ljava/lang/reflect/Field;"),
            Map.entry(CLASS + ".getFields", "(Ljava/lang/Class;)[Ljava/lang/reflect/Field;"),
            Map.entry(CLASS + ".isInstance", "(Ljava/lang/Class;Ljava/lang/Object;)Z"),
            Map.entry(CLASS + ".cast", "(Ljava/lang/Class;Ljava/lang/Object;)Ljava/lang/Object;"),
            Map.entry(CLASS + ".isAssignableFrom", "(Ljava/lang/Class;Ljava/lang/Class;)Z"),
            Map.entry(LOOKUP + ".findVirtual", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;"
                    + "Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"),
            Map.entry(LOOKUP + ".findStatic", "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/Class;"
                    + "Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"),
            Map.entry(METHOD + ".invoke", "(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)"
                    + "Ljava/lang/Object;"),
            Map.entry(FIELD + ".get", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)Ljava/lang/Object;"),
            Map.entry(FIELD + ".set", "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V"),
            Map.entry(FIELD + ".getInt", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)I"),
            Map.entry(FIELD + ".getLong", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)J"),
            Map.entry(FIELD + ".getBoolean", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)Z"),
            Map.entry(FIELD + ".getDouble", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)D"),
            Map.entry(FIELD + ".getFloat", "(Ljava/lang/reflect/Field;Ljava/lang/Object;)F"),
            Map.entry(FIELD + ".setInt", "(Ljava/lang/reflect/Field;Ljava/lang/Object;I)V"),
            Map.entry(FIELD + ".setLong", "(Ljava/lang/reflect/Field;Ljava/lang/Object;J)V"),
            Map.entry(FIELD + ".setBoolean", "(Ljava/lang/reflect/Field;Ljava/lang/Object;Z)V"),
            Map.entry(FIELD + ".setDouble", "(Ljava/lang/reflect/Field;Ljava/lang/Object;D)V"),
            Map.entry(FIELD + ".setFloat", "(Ljava/lang/reflect/Field;Ljava/lang/Object;F)V"));
    private static final List<String> OWNERS = List.of(CLASS, METHOD, FIELD, LOOKUP);

    private static final Set<String> ASKS = Set.of(CLASS + ".cast", CLASS + ".isInstance",
            CLASS + ".isAssignableFrom", LOOKUP + ".findVirtual");

    static final Map<String, String> FOR_NAME = Map.of(
            "(Ljava/lang/String;)Ljava/lang/Class;", "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Class;",
            "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;",
            "(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;");

    private static final int CLASS_CONSTANTS = Opcodes.V1_5;

    private ReflectionBridge() {
    }

    static boolean names(byte[] classBytes, @Nullable Set<String> only) {
        int[] starts = PoolStarts.take(classBytes);
        try {
            int size = PoolStarts.readShort(classBytes, 8);
            for (int entry = 1; entry < size; entry++) {
                int tag = classBytes[starts[entry]];
                if (tag == 5 || tag == 6) {
                    entry++;
                } else if (tag == 10 && isBridged(classBytes, starts, starts[entry], only)) {
                    return true;
                }
            }
            return false;
        } finally {
            PoolStarts.giveBack(starts);
        }
    }

    private static boolean isBridged(byte[] bytes, int[] starts, int at, @Nullable Set<String> only) {
        int owner = starts[PoolStarts.readShort(bytes, starts[PoolStarts.readShort(bytes, at + 1)] + 1)];
        for (String one : OWNERS) {
            if (PoolStarts.isText(bytes, owner, one)) {
                int named = starts[PoolStarts.readShort(bytes, at + 3)];
                String name = PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, named + 1)]);
                String desc = PoolStarts.readText(bytes, starts[PoolStarts.readShort(bytes, named + 3)]);
                String bridge = only == null || only.contains(one + "." + name) ? CALLS.get(one + "." + name) : null;
                return (bridge != null && hasSameArgs(bridge, one, desc))
                        || (only == null && one.equals(CLASS) && name.equals("forName") && FOR_NAME.containsKey(desc));
            }
        }
        return false;
    }

    public static byte[] rewrite(byte[] classBytes) {
        if (!names(classBytes, null)) {
            return classBytes;
        }
        ClassNode node = ClassNodes.read(classBytes, 0);

        if (!rewrite(node)) {
            return classBytes;
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static byte[] rewriteAsks(byte[] classBytes) {
        if (!names(classBytes, ASKS)) {
            return classBytes;
        }
        ClassNode node = ClassNodes.read(classBytes, 0);
        if (!rewrite(node, ASKS)) {
            return classBytes;
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    static boolean rewrite(ClassNode node) {
        return rewrite(node, null);
    }

    private static boolean rewrite(ClassNode node, @Nullable Set<String> only) {
        if (node.name.equals(BRIDGE)) {
            return false;
        }
        boolean changed = false;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && (only == null || only.contains(call.owner + "." + call.name))) {
                    String descriptor = CALLS.get(call.owner + "." + call.name);
                    if (descriptor != null && hasSameArgs(descriptor, call.owner, call.desc)) {
                        method.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, call.name,
                                descriptor, false));
                        changed = true;
                    }
                }
                if (only == null && insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.equals(CLASS) && call.name.equals("forName")
                        && FOR_NAME.containsKey(call.desc) && (node.version & 0xFFFF) >= CLASS_CONSTANTS) {
                    method.instructions.insertBefore(insn, new LdcInsnNode(Type.getObjectType(node.name)));
                    method.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, BRIDGE, call.name,
                            FOR_NAME.get(call.desc), false));

                    method.maxStack++;
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static boolean hasSameArgs(String bridge, String owner, String desc) {
        return bridge.equals("(L" + owner + ";" + desc.substring(1));
    }
}
