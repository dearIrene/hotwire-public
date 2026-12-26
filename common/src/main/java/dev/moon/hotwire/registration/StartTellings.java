package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.redefine.ArrivingClasses;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.HandlerGuards;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class StartTellings {
    private static final Logger LOGGER = LoggerFactory.getLogger(StartTellings.class);

    record Told(String owner, String field, String listener, String method) {
    }

    public record Telling(Object event, Consumer<Object> tell) {
    }

    private StartTellings() {
    }

    public static List<Telling> find(byte[] game, String event, String invoker, ClassLoader loader) {
        List<Telling> found = new ArrayList<>();
        for (Told told : findTold(game, event, invoker)) {
            String owner = told.owner().replace('/', '.');
            if (ArrivingClasses.isArriving(owner)) {
                continue;
            }
            try {
                Class<?> holder = Class.forName(owner, false, loader);
                if (!FieldSlots.isSetUp(holder)) {
                    continue;
                }
                Field field = holder.getDeclaredField(told.field());
                field.setAccessible(true);
                Object held = field.get(null);
                Method method = Class.forName(told.listener().replace('/', '.'), false, loader)
                        .getMethod(told.method());
                method.setAccessible(true);
                if (held != null) {
                    found.add(new Telling(held, asConsumer(method)));
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                LOGGER.info("[Hotwire] {}.{}, told as the game started, cannot be told again: {}", owner, told.field(),
                        e.toString());
            }
        }
        return found;
    }

    @SuppressWarnings("unchecked")
    private static Consumer<Object> asConsumer(Method method) throws IllegalAccessException {
        return MethodHandleProxies.asInterfaceInstance(Consumer.class, MethodHandles.lookup().unreflect(method)
                .asType(MethodType.methodType(void.class, Object.class)));
    }

    static Set<Told> findTold(byte[] game, String event, String invoker) {
        ClassNode node = ClassNodes.read(game, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Set<String> hooks = new HashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.name.equals("<init>") ? method.instructions.toArray()
                    : new AbstractInsnNode[0]) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                    hooks.add(call.name);
                } else if (insn instanceof InvokeDynamicInsnNode site && HandlerGuards.isSite(site.bsm)) {
                    hooks.add(site.name);
                }
            }
        }
        Set<Told> told = new LinkedHashSet<>();
        for (MethodNode method : node.methods) {
            if (!hooks.contains(method.name) || method.name.indexOf('$') < 0) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                Told one = insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                        && field.desc.equals(event) ? findCall(field, invoker) : null;
                if (one != null) {
                    told.add(one);
                }
            }
        }
        return told;
    }

    private static @Nullable Told findCall(FieldInsnNode field, String invoker) {
        AbstractInsnNode asked = findNext(field);
        AbstractInsnNode cast = asked instanceof MethodInsnNode call && call.name.equals(invoker) ? findNext(call) : null;
        AbstractInsnNode called = cast != null && cast.getOpcode() == Opcodes.CHECKCAST ? findNext(cast) : null;
        return called instanceof MethodInsnNode call && call.desc.equals("()V")
                ? new Told(field.owner, field.name, call.owner, call.name) : null;
    }

    private static @Nullable AbstractInsnNode findNext(AbstractInsnNode insn) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }
}
