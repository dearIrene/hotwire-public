package dev.moon.hotwire.jar;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class PluginShape {
    private static final String CLASS_NODE = "Lorg/objectweb/asm/tree/ClassNode;";

    private PluginShape() {
    }

    private static final Set<String> REGISTRIES = Set.of("org/spongepowered/asm/mixin/injection/InjectionPoint",
            "org/spongepowered/asm/mixin/injection/selectors/TargetSelector",
            "org/spongepowered/asm/mixin/injection/struct/InjectionInfo");

    public static boolean transforms(String plugin, Function<String, byte @Nullable []> bytesOf) {
        return isShaping(plugin, bytesOf, true);
    }

    public static boolean isEditingClasses(String plugin, Function<String, byte @Nullable []> bytesOf) {
        return isShaping(plugin, bytesOf, false);
    }

    private static boolean isShaping(String plugin, Function<String, byte @Nullable []> bytesOf, boolean registering) {
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                return false;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                if ((method.name.equals("preApply") || method.name.equals("postApply"))
                        && method.desc.contains(CLASS_NODE) && readsClass(method)) {
                    return true;
                }
                if (registering && isRegisteringWithMixin(method)) {
                    return true;
                }
            }
            at = node.superName;
        }
        return false;
    }

    public static Set<String> findTexts(String plugin, Function<String, byte @Nullable []> bytesOf) {
        Set<String> texts = new HashSet<>();
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                break;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) {
                        texts.add(text);
                    }
                }
            }
            at = node.superName;
        }
        return texts;
    }

    private static final Set<String> STARTING = Set.of("onLoad", "<init>", "<clinit>");
    private static final int CALLS = 2;

    public static final String ALL_MODS = "*";

    public static Set<String> findExtensions(String plugin, Set<String> extensions,
            Function<String, byte @Nullable []> bytesOf) {
        Reach reach = findReach(plugin, STARTING::contains, bytesOf);
        Set<String> found = new TreeSet<>(extensions);
        found.retainAll(reach.own());
        for (MethodNode method : reach.methods()) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW
                        && extensions.contains(type.desc.replace('/', '.'))) {
                    found.add(type.desc.replace('/', '.'));
                }
            }
        }
        return found;
    }

    public static Set<String> findAsked(String plugin, boolean starting,
            Function<String, byte @Nullable []> bytesOf) {
        Set<String> texts = new TreeSet<>();
        for (MethodNode method : findReach(plugin, name -> !starting || STARTING.contains(name), bytesOf).methods()) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) {
                    texts.add(text);
                } else if (insn instanceof MethodInsnNode call && call.name.equals("getAllMods")) {
                    texts.add(ALL_MODS);
                }
            }
        }
        return texts;
    }

    private record Reach(Set<String> own, Set<MethodNode> methods) {
    }

    private static Reach findReach(String plugin, Predicate<String> begins,
            Function<String, byte @Nullable []> bytesOf) {
        Map<String, Optional<ClassNode>> read = new HashMap<>();
        Function<String, Optional<ClassNode>> nodes = name -> read.computeIfAbsent(name, key ->
                Optional.ofNullable(isLibrary(key) ? null : bytesOf.apply(key)).map(bytes -> ClassNodes.read(bytes,
                        ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES)));
        Set<String> own = new HashSet<>();
        List<MethodNode> calling = new ArrayList<>();
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null; depth++) {
            ClassNode node = nodes.apply(at).orElse(null);
            if (node == null) {
                break;
            }
            own.add(at.replace('/', '.'));
            node.methods.stream().filter(method -> begins.test(method.name)).forEach(calling::add);
            at = node.superName;
        }
        Set<MethodNode> seen = new HashSet<>(calling);
        for (int calls = 0; calls < CALLS && !calling.isEmpty(); calls++) {
            List<MethodNode> next = new ArrayList<>();
            for (MethodNode method : calling) {
                for (AbstractInsnNode insn : method.instructions) {
                    findCalled(insn, nodes).stream().filter(seen::add).forEach(next::add);
                }
            }
            calling = next;
        }
        return new Reach(own, seen);
    }

    private static List<MethodNode> findCalled(AbstractInsnNode insn, Function<String, Optional<ClassNode>> nodes) {
        List<MethodNode> called = new ArrayList<>();
        if (insn instanceof MethodInsnNode call) {
            addCalled(call.owner, call.name + call.desc, nodes, called);
        } else if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC) {
            addCalled(field.owner, "", nodes, called);
        } else if (insn instanceof InvokeDynamicInsnNode made) {
            for (Object argument : made.bsmArgs) {
                if (argument instanceof Handle handle) {
                    addCalled(handle.getOwner(), handle.getName() + handle.getDesc(), nodes, called);
                }
            }
        }
        return called;
    }

    private static void addCalled(String owner, String called, Function<String, Optional<ClassNode>> nodes,
            List<MethodNode> into) {
        nodes.apply(owner).ifPresent(node -> node.methods.stream()
                .filter(one -> (one.name + one.desc).equals(called) || one.name.equals("<clinit>"))
                .forEach(into::add));
    }

    private static boolean isLibrary(String name) {
        return name.startsWith("java/") || name.startsWith("javax/") || name.startsWith("org/spongepowered/")
                || name.startsWith("org/objectweb/") || name.startsWith("net/minecraft/")
                || name.startsWith("net/fabricmc/") || name.startsWith("org/slf4j/");
    }

    public static boolean isReshapingFirstOnly(String plugin, Function<String, byte @Nullable []> bytesOf) {
        boolean first = false;
        String at = plugin.replace('.', '/');
        for (int depth = 0; depth < 8 && at != null && !at.startsWith("java/")
                && !at.startsWith("org/spongepowered/"); depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                return false;
            }
            ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode method : node.methods) {
                boolean shapes = method.desc.contains(CLASS_NODE) && readsClass(method);
                if (isRegisteringWithMixin(method) || (shapes && method.name.equals("postApply"))) {
                    return false;
                }
                first |= shapes && method.name.equals("preApply");
            }
            at = node.superName;
        }
        return first;
    }

    private static boolean isRegisteringWithMixin(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.name.equals("register")
                    && REGISTRIES.contains(call.owner)) {
                return true;
            }
        }
        return false;
    }

    private static boolean readsClass(MethodNode method) {
        Type[] arguments = Type.getArgumentTypes(method.desc);
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        int classNode = -1;
        for (Type argument : arguments) {
            if (argument.getDescriptor().equals(CLASS_NODE)) {
                classNode = slot;
            }
            slot += argument.getSize();
        }
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == classNode) {
                return true;
            }
        }
        return false;
    }
}
