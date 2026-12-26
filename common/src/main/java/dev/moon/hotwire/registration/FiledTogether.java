package dev.moon.hotwire.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class FiledTogether {
    private FiledTogether() {
    }

    @SuppressWarnings("ReferenceEquality")
    static List<Object> findBeside(Class<?> owner, Object container, String name, @Nullable Object filed) {
        Set<String> maps = new HashSet<>();
        Map<String, Object> holding = new HashMap<>();
        Fields.forEachStatic(owner, (type, at, held) -> {
            boolean holds = held != container && isHolding(held, name, filed);
            FieldSlots.Slot field = holds || held == container ? Fields.findStatic(type, at) : null;
            if (field != null && holds) {
                holding.put(field.getName(), held);
            } else if (field != null) {
                maps.add(field.getName());
            }
        });
        ClassNode node = maps.isEmpty() || holding.isEmpty() ? null : LazyFields.read(owner);
        if (node == null) {
            return List.of();
        }
        Set<String> beside = new HashSet<>();
        for (MethodNode method : node.methods) {
            Set<String> filled = findFilled(node.name, method);
            if (maps.stream().anyMatch(filled::contains)) {
                beside.addAll(filled);
            }
        }
        beside.retainAll(holding.keySet());
        return beside.stream().map(field -> Objects.requireNonNull(holding.get(field))).toList();
    }

    static @Nullable Object findFiled(Map<Object, Object> entries, @Nullable Object value) {
        return value != null && !ValueOwners.isPlain(value) && count(entries.values(), value) == 1 ? value : null;
    }

    static Set<String> findTexts(Object item) {
        Set<String> texts = new HashSet<>();
        for (FieldSlots.Slot field : Fields.getReferenceFields(item.getClass(), false)) {
            if (CollectionParts.read(field, item) instanceof String text) {
                texts.add(text);
            }
        }
        return texts;
    }

    static boolean isInNone(Collection<?> items, String text) {
        return items.stream().noneMatch(item -> item != null && findTexts(item).contains(text));
    }

    private static boolean isHolding(Object held, String name, @Nullable Object filed) {
        if (held.getClass().getClassLoader() != null) {
            return false;
        }
        if (held instanceof Collection<?> items) {
            return (items instanceof SortedSet<?> ? new ArrayList<>(items) : items).contains(name)
                    || count(items, filed) > 0;
        }
        return held instanceof Map<?, ?> others && count(others.values(), filed) > 0;
    }

    @SuppressWarnings("ReferenceEquality")
    private static long count(Collection<?> items, @Nullable Object item) {
        return item == null ? 0 : items.stream().filter(one -> one == item).count();
    }

    private static Set<String> findFilled(String owner, MethodNode method) {
        Set<String> filled = new HashSet<>();
        @Nullable String last = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                    && field.owner.equals(owner) && field.desc.charAt(0) == 'L') {
                last = field.name;
            } else if (last != null && insn instanceof MethodInsnNode call && call.getOpcode() != Opcodes.INVOKESTATIC
                    && (call.name.startsWith("put") || call.name.startsWith("add"))
                    && Type.getArgumentTypes(call.desc).length > 0) {
                filled.add(last);
                last = null;
            }
        }
        return filled;
    }
}
