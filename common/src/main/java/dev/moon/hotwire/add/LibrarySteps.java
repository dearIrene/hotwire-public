package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LibrarySteps {
    private static final Logger LOGGER = LoggerFactory.getLogger(LibrarySteps.class);
    private static final String LOADER = "net/fabricmc/loader/api/FabricLoader";

    private final List<Step> steps = new ArrayList<>();
    private final List<Method> gatherers = new ArrayList<>();
    private final List<Remade> remade = new ArrayList<>();

    private record Step(String library, Field flag, @Nullable Method step, List<Holder> holders) {
        boolean isGrown() {
            return this.holders.stream().anyMatch(holder -> !holder.had().keySet().containsAll(holder.map().keySet()));
        }
    }

    private record Remade(Field flag, Field map, Object closed) {
    }

    private record Holder(Map<Object, Object> map, Map<Object, Object> had) {
    }

    public void open(String library, Class<?> type, byte[] bytes) {
        ClassNode node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_STATIC) == 0 || method.name.startsWith("<")) {
                continue;
            }
            try {
                if (isGatherer(method)) {
                    this.gatherers.add(open(type.getDeclaredMethod(method.name)));
                }
                String flag = findFlagSetBy(node, method);
                if (flag != null) {
                    this.openStep(library, type, node, method, flag);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.debug("[Hotwire] {}.{} cannot be run again for a mod added late", type.getName(), method.name,
                        e);
            }
        }
    }

    private void openStep(String library, Class<?> type, ClassNode node, MethodNode method, String flagName)
            throws ReflectiveOperationException {
        Field flag = open(type.getDeclaredField(flagName));
        if (flag.getBoolean(null) && this.openRemade(type, node, method, flag)) {
            return;
        }
        List<Holder> holders = new ArrayList<>();
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETSTATIC
                    && read.owner.equals(node.name)
                    && open(type.getDeclaredField(read.name)).get(null) instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> own = (Map<Object, Object>) map;

                own.keySet().removeIf(key -> false);
                holders.add(new Holder(own, new LinkedHashMap<>(own)));
            }
        }
        if (holders.isEmpty() || !flag.getBoolean(null)) {
            return;
        }
        boolean isRunAtStart = method.desc.equals("()V");
        Method step = isRunAtStart ? open(type.getDeclaredMethod(method.name)) : null;
        flag.setBoolean(null, false);
        this.steps.add(new Step(library, flag, step, holders));
    }

    private boolean openRemade(Class<?> type, ClassNode node, MethodNode method, Field flag)
            throws ReflectiveOperationException {
        boolean isOpened = false;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode set && set.getOpcode() == Opcodes.PUTSTATIC
                    && set.owner.equals(node.name)) {
                Field field = open(type.getDeclaredField(set.name));
                if (field.getType() == Map.class && field.get(null) instanceof Map<?, ?> closed) {
                    Map<Object, Object> filled = new LinkedHashMap<>();
                    closed.forEach((key, value) -> filled.put(key,
                            value instanceof Collection<?> all ? new LinkedHashSet<>(all) : value));
                    field.set(null, filled);
                    this.remade.add(new Remade(flag, field, closed));
                    isOpened = true;
                }
            }
        }
        if (isOpened) {
            flag.setBoolean(null, false);
        }
        return isOpened;
    }

    private static <T extends AccessibleObject> T open(T member) {
        member.setAccessible(true);
        return member;
    }

    private static @Nullable String findFlagSetBy(ClassNode node, MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode set && set.getOpcode() == Opcodes.PUTSTATIC && set.desc.equals("Z")
                    && set.owner.equals(node.name) && set.getPrevious() != null
                    && set.getPrevious().getOpcode() == Opcodes.ICONST_1
                    && node.methods.stream().anyMatch(other -> !other.equals(method) && isGuardedBy(other, set))) {
                return set.name;
            }
        }
        return null;
    }

    private static boolean isGuardedBy(MethodNode method, FieldInsnNode flag) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETSTATIC
                    && read.owner.equals(flag.owner) && read.name.equals(flag.name)
                    && read.getNext() instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.IFEQ) {
                for (AbstractInsnNode at = jump.getNext(); at != null && !at.equals(jump.label); at = at.getNext()) {
                    if (at.getOpcode() == Opcodes.ATHROW) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isGatherer(MethodNode method) {
        boolean asksEntrypoints = false;
        boolean namesAnnotation = false;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                asksEntrypoints |= call.owner.equals(LOADER) && call.name.equals("getEntrypointContainers");
                namesAnnotation |= call.name.equals("getAnnotation") && call.getPrevious() instanceof LdcInsnNode named
                        && named.cst instanceof Type;
            }
        }
        return asksEntrypoints && namesAnnotation && method.desc.equals("()V");
    }

    public void gather() {
        if (!this.steps.isEmpty()) {
            this.gatherers.forEach(LibrarySteps::call);
        }
    }

    public void run() {
        for (Step each : this.steps) {
            Method step = each.step();
            if (step == null || isSet(each) || !each.isGrown()) {
                continue;
            }
            for (Holder holder : each.holders()) {
                holder.map().keySet().removeAll(holder.had().keySet());
            }
            LOGGER.info("[Hotwire] {}'s own {} runs again for {}", each.library(), step.getName(),
                    each.holders().stream().map(holder -> holder.map().keySet()).toList());
            try {
                call(step);
            } finally {
                for (Holder holder : each.holders()) {
                    Map<Object, Object> now = new LinkedHashMap<>(holder.map());
                    holder.map().clear();
                    holder.map().putAll(holder.had());
                    holder.map().putAll(now);
                }
            }
        }
    }

    public void close(boolean failed) {
        for (Step each : this.steps) {
            try {
                each.flag().setBoolean(null, true);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            if (failed) {
                each.holders().forEach(holder -> holder.map().keySet().retainAll(holder.had().keySet()));
            }
        }
        if (failed) {
            for (Remade each : this.remade) {
                try {
                    each.map().set(null, each.closed());
                    each.flag().setBoolean(null, true);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        this.remade.clear();
        this.steps.clear();
        this.gatherers.clear();
    }

    private static boolean isSet(Step step) {
        try {
            return step.flag().getBoolean(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void call(Method method) {
        try {
            method.invoke(null);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException thrown) {
                throw thrown;
            }
            if (e.getCause() instanceof Error thrown) {
                throw thrown;
            }
            throw new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
