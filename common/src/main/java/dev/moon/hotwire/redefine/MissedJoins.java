package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

public final class MissedJoins {
    private static final Map<String, Map<String, Set<String>>> OFF_THEN = new ConcurrentHashMap<>();

    private MissedJoins() {
    }

    static void note(String moment) {
        Set<String> off = HandlerGuards.getOff();
        if (off.isEmpty()) {
            forget(moment);
        } else {
            OFF_THEN.computeIfAbsent(findOwner(moment), any -> new ConcurrentHashMap<>()).put(findName(moment), off);
        }
    }

    static void forget(String moment) {
        Map<String, Set<String>> moments = OFF_THEN.get(findOwner(moment));
        if (moments != null) {
            moments.remove(findName(moment));
        }
    }

    public static void forgetRun(Collection<String> classNames) {
        for (String name : classNames) {
            Map<String, Set<String>> moments = OFF_THEN.get(name);
            if (moments != null) {
                moments.replaceAll((moment, mixins) -> {
                    Set<String> left = new HashSet<>(mixins);
                    left.removeIf(mixin -> !HandlerGuards.isOff(mixin));
                    return Set.copyOf(left);
                });
            }
        }
    }

    static boolean isAnyOff(String className, Set<String> owns) {
        return OFF_THEN.getOrDefault(className, Map.of()).values().stream()
                .anyMatch(off -> off.stream().anyMatch(mixin -> owns.contains(mixin.replace('.', '/'))));
    }

    static Map<String, String> find(String className, byte @Nullable [] bytes) {
        Map<String, Set<String>> moments = OFF_THEN.getOrDefault(className, Map.of());
        if (bytes == null || moments.values().stream().allMatch(Set::isEmpty)) {
            return Map.of();
        }
        ClassNode node = ClassNodes.read(bytes, 0);
        Map<String, MethodNode> handlers = new HashMap<>();
        for (MethodNode method : node.methods) {
            if (InitHookReplay.isHandler(method.desc) && HandlerGuards.findMerged(method) != null) {
                handlers.put(method.name, method);
            }
        }
        Map<String, String> found = new HashMap<>();
        for (MethodNode method : node.methods) {
            Set<String> off = moments.getOrDefault(InitHookReplay.findMoment(method.name), Set.of());
            for (AbstractInsnNode insn : off.isEmpty() ? new AbstractInsnNode[0] : method.instructions.toArray()) {
                String called = insn instanceof MethodInsnNode call && call.owner.equals(className) ? call.name
                        : insn instanceof InvokeDynamicInsnNode site && HandlerGuards.isSite(site.bsm) ? site.name
                        : null;
                MethodNode handler = called == null ? null : handlers.get(called);
                String mixin = handler == null ? null : HandlerGuards.findMerged(handler);
                if (handler != null && mixin != null && off.contains(mixin)) {
                    found.put(ChangedStatics.makeKey(handler.name) + handler.desc, mixin);
                }
            }
        }
        return found;
    }

    private static String findOwner(String moment) {
        return moment.substring(0, moment.indexOf('.'));
    }

    private static String findName(String moment) {
        return moment.substring(moment.indexOf('.') + 1, moment.indexOf('('));
    }
}
