package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.ClassNodes;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BuiltCodecs {
    private static final Logger LOGGER = LoggerFactory.getLogger(BuiltCodecs.class);
    private static final Set<String> CODECS = Set.of("Lcom/mojang/serialization/Codec;",
            "Lcom/mojang/serialization/MapCodec;", "Lnet/minecraft/network/codec/StreamCodec;",
            "Lnet/minecraft/class_9139;");

    public interface Loaded {
        List<Class<?>> findSetUp(Collection<Class<?>> own, Set<String> methods);

        byte @Nullable [] findBytes(Class<?> type);
    }

    private static volatile @Nullable Loaded loaded;

    private static volatile Map<Class<?>, List<String>> due = Map.of();

    private BuiltCodecs() {
    }

    public static void readWith(Loaded by) {
        loaded = by;
    }

    public static void findDue(ClassRebuilder.@Nullable PreparedRebuild prepared) {
        due = Map.of();
        Loaded classes = loaded;
        if (prepared == null || classes == null) {
            return;
        }
        Set<String> makers = new HashSet<>();
        Set<String> open = new HashSet<>();
        Set<Class<?>> own = new HashSet<>();
        for (Class<?> type : prepared.splits().keySet()) {
            String name = Type.getInternalName(type);
            byte[] now = prepared.mixed().get(name);
            byte[] before = prepared.before().get(name);
            Set<String> gained = now == null || before == null ? Set.of() : findMakersGained(now, before);
            if (now != null && !gained.isEmpty()) {
                own.add(type);
                makers.addAll(gained);

                ClassHeader.of(now).methods().stream().filter(method -> gained.contains(name + "." + method.name())
                        && (method.access() & (Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC)) == 0)
                        .forEach(method -> open.add(name + "." + method.name()));
            }
        }
        if (makers.isEmpty()) {
            return;
        }
        Map<Class<?>, List<String>> found = new LinkedHashMap<>();
        for (Class<?> type : classes.findSetUp(own, open)) {
            byte[] bytes = classes.findBytes(type);
            List<String> built = bytes == null ? List.of() : findBuiltThrough(bytes, makers);
            if (!built.isEmpty()) {
                found.put(type, built);
            }
        }
        due = found;
        LOGGER.debug("[Hotwire] {} hooked now built codecs before, to be built again: {}", makers, found);
    }

    public static boolean isAnyDue() {
        return !due.isEmpty();
    }

    public static void buildDue() {
        Map<Class<?>, List<String>> now = due;
        due = Map.of();
        Loaded classes = loaded;
        if (classes == null) {
            return;
        }
        now.forEach((type, keys) -> {
            byte[] running = classes.findBytes(type);
            if (running == null) {
                return;
            }

            for (String key : keys) {
                for (Field field : ReplacedStatics.listFields(type)) {
                    if (key.equals(field.getName() + field.getType().descriptorString())) {
                        build(type, running, field);
                    }
                }
            }
        });
    }

    private static void build(Class<?> type, byte[] running, Field field) {
        try {
            field.setAccessible(true);
            Object old = field.get(null);
            Object made = InitialValues.ofStatic(type, running, field.getName(), field.getType().descriptorString())
                    .orElse(null);
            boolean took = ChangedStatics.giveState(old, made) != null;
            LOGGER.info("[Hotwire] {}.{} {}", type.getName(), field.getName(), took
                    ? "took in place what its setup builds with the mods there now"
                    : "stays as it was built before the mods were there");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] {}.{} stays as it was built before the mods were there: {}", type.getName(),
                    field.getName(), e.toString());
        }
    }

    static Set<String> findMakersGained(byte[] now, byte[] before) {
        ClassHeader header = ClassHeader.of(now);
        if (header.fields().stream().noneMatch(field -> field.isStatic() && CODECS.contains(field.desc()))
                && header.methods().stream().noneMatch(method -> CODECS.contains(
                        method.desc().substring(method.desc().indexOf(')') + 1)))) {
            return Set.of();
        }
        ClassNode node = ClassNodes.read(now, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Map<String, Set<String>> had = findHooks(ClassNodes.read(before,
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES));
        Set<String> makers = new HashSet<>();
        findHooks(node).forEach((method, hooks) -> {
            if (!had.getOrDefault(method, Set.of()).containsAll(hooks)) {
                makers.add(method);
            }
        });
        Deque<String> left = new ArrayDeque<>(makers);
        while (!left.isEmpty()) {
            Set<String> one = Set.of(left.pop());
            for (MethodNode method : node.methods) {
                String name = node.name + "." + method.name;
                if (isMaker(method) && !makers.contains(name) && runsAny(method.instructions, one)) {
                    makers.add(name);
                    left.add(name);
                }
            }
        }
        return makers;
    }

    static List<String> findBuiltThrough(byte[] bytes, Set<String> makers) {
        ClassNode node = RetainedInitializers.read(bytes);
        Set<String> codecs = new HashSet<>();
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0 && CODECS.contains(field.desc)) {
                codecs.add(field.name + field.desc);
            }
        }
        Map<String, InsnList> slices = codecs.isEmpty() ? Map.of()
                : FieldInitializers.findStaticSlices(node.name, node, codecs);
        return StaticRecomputation.findStored(node).stream()
                .filter(key -> slices.containsKey(key) && runsAny(slices.get(key), makers)).toList();
    }

    private static boolean isMaker(MethodNode method) {
        return !method.name.startsWith("hotwire$") && ((method.access & Opcodes.ACC_SYNTHETIC) != 0 || ((method.access & Opcodes.ACC_STATIC) != 0
                && CODECS.contains(Type.getReturnType(method.desc).getDescriptor())));
    }

    private static Map<String, Set<String>> findHooks(ClassNode node) {
        Map<String, Set<String>> hooks = new HashMap<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : isMaker(method) ? method.instructions : new InsnList()) {
                String called = insn instanceof MethodInsnNode call ? call.name
                        : insn instanceof InvokeDynamicInsnNode site ? site.name : null;
                if (called != null && HandlerGuards.findModInHandlerName(called) != null) {
                    hooks.computeIfAbsent(node.name + "." + method.name, any -> new HashSet<>())
                            .add(ChangedStatics.makeKey(called));
                }
            }
        }
        return hooks;
    }

    private static boolean runsAny(InsnList code, Set<String> methods) {
        return Arrays.stream(code.toArray()).flatMap(insn -> insn instanceof MethodInsnNode call
                ? Stream.of(call.owner + "." + call.name) : insn instanceof InvokeDynamicInsnNode made
                ? Arrays.stream(made.bsmArgs).filter(Handle.class::isInstance).map(Handle.class::cast)
                        .map(run -> run.getOwner() + "." + run.getName()) : Stream.empty())
                .anyMatch(methods::contains);
    }
}
