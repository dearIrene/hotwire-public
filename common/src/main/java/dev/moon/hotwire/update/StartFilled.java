package dev.moon.hotwire.update;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ModManifest;
import dev.moon.hotwire.update.JarDiff.ClassChange;
import dev.moon.hotwire.update.JarDiff.ClassDiff;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

final class StartFilled {
    private static final Set<String> STARTS = Set.of("onInitialize", "onInitializeClient", "onPreLaunch");

    private final Map<String, byte[]> incoming;
    private final Map<String, @Nullable ClassNode> nodes = new HashMap<>();

    private final Set<String> made = new TreeSet<>();

    private final Map<String, List<String>> madeWith = new HashMap<>();

    private StartFilled(Map<String, byte[]> incoming) {
        this.incoming = incoming;
    }

    static List<String> find(List<ClassDiff> classes, Map<String, byte[]> running, Map<String, byte[]> incoming,
            ModManifest manifest) {
        return new StartFilled(incoming).find(classes, running, manifest);
    }

    static NamedLater findNamedLater(List<ClassDiff> classes, Map<String, byte[]> running,
            Map<String, byte[]> incoming, ModManifest manifest) {
        return new StartFilled(incoming).findNamedLater(classes, running, manifest);
    }

    record NamedLater(List<String> held, List<String> makers) {
    }

    private NamedLater findNamedLater(List<ClassDiff> classes, Map<String, byte[]> running, ModManifest manifest) {
        Set<String> known = new HashSet<>();
        Map<String, List<String>> methodsOf = new HashMap<>();
        for (ClassDiff diff : classes) {
            byte[] was = diff.change() == ClassChange.IDENTICAL ? null : running.get(diff.name() + ".class");
            if (was != null) {
                forEachText(ClassNodes.read(was, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES),
                        (method, text) -> known.add(text));
            }
            ClassNode now = diff.change() == ClassChange.IDENTICAL ? null : this.findNode(diff.name());
            if (now != null) {
                forEachText(now, (method, text) -> methodsOf.computeIfAbsent(text, each -> new ArrayList<>())
                        .add(now.name + "." + method));
            }
        }
        methodsOf.keySet().removeAll(known);
        methodsOf.values().removeIf(methods -> methods.size() < 2);
        if (methodsOf.isEmpty()) {
            return new NamedLater(List.of(), List.of());
        }
        List<String> starts = new ArrayList<>(this.findStarts(manifest));

        classes.stream().filter(diff -> diff.change() != ClassChange.ADDED)
                .forEach(diff -> starts.add(diff.name() + ".<clinit>()V"));
        Set<String> ran = this.walk(starts, (method, insn) -> { });
        Set<String> found = new TreeSet<>();
        Set<String> makers = new TreeSet<>();
        for (List<String> methods : methodsOf.values()) {
            List<String> started = methods.stream().filter(method -> ran.contains(method)
                    && !method.endsWith(".<clinit>()V")).toList();

            Set<String> copies = new HashSet<>();
            started.forEach(method -> copies.add(withoutPackage(method)));
            if (methods.stream().anyMatch(method -> !ran.contains(method)
                    && !copies.contains(withoutPackage(method)))) {
                List<String> making = started.stream().filter(method -> ListMakers.isMaker(method, running,
                        this.incoming)).toList();
                makers.addAll(making);
                if (making.isEmpty()) {
                    started.forEach(method -> found.add(method.substring(0, method.indexOf('.'))));
                }
            }
        }
        return new NamedLater(List.copyOf(found), List.copyOf(makers));
    }

    private static String withoutPackage(String method) {
        return method.substring(method.lastIndexOf('/', method.indexOf('.')) + 1);
    }

    private static void forEachText(ClassNode node, BiConsumer<String, String> each) {
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LdcInsnNode text && text.cst instanceof String key && key.length() > 1
                        && key.chars().noneMatch(Character::isWhitespace)
                        && key.chars().anyMatch(Character::isLetter)
                        && !(nextReal(insn) instanceof MethodInsnNode taker && (taker.owner.startsWith("java/io/")
                                || taker.owner.startsWith("java/nio/file/")))) {
                    each.accept(method.name + method.desc, key);
                }
            }
        }
    }

    private List<String> find(List<ClassDiff> classes, Map<String, byte[]> running, ModManifest manifest) {
        for (ClassDiff diff : classes) {
            ClassNode now = diff.change() == ClassChange.IDENTICAL ? null : this.findNode(diff.name());
            MethodNode setup = now == null ? null : findMethod(now, "<clinit>()V");
            if (setup == null) {
                continue;
            }
            byte[] was = running.get(diff.name() + ".class");
            Map<String, Integer> before = was == null ? Map.of() : countMade(findMethod(ClassNodes.read(was,
                    ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES), "<clinit>()V"));
            countMade(setup).forEach((name, count) -> {
                if (count > before.getOrDefault(name, 0)) {
                    for (ClassNode type = this.findNode(name); type != null; type = this.findNode(type.superName)) {
                        this.made.add(type.name);
                    }
                }
            });
        }
        for (String name : this.made) {
            Objects.requireNonNull(this.findNode(name)).methods.forEach(method -> this.madeWith
                    .computeIfAbsent(method.name + method.desc, each -> new ArrayList<>()).add(name));
        }
        Map<String, Set<String>> empty = new HashMap<>();
        for (String name : this.made) {
            ClassNode node = this.findNode(name);
            if (node == null) {
                continue;
            }
            Set<String> stored = this.findStored(node.methods.stream().filter(each -> each.name.equals("<init>"))
                    .map(each -> name + "." + each.name + each.desc).toList());
            for (FieldNode field : node.fields) {
                String key = name + "." + field.name + " " + field.desc;
                if ((field.access & Opcodes.ACC_STATIC) == 0 && field.desc.length() > 1 && !stored.contains(key)) {
                    empty.computeIfAbsent(name, each -> new HashSet<>()).add(key);
                }
            }
        }
        if (empty.isEmpty()) {
            return List.of();
        }
        Set<String> filledBySetup = new HashSet<>();

        for (ClassDiff diff : classes) {
            if (diff.change() == ClassChange.ADDED) {
                filledBySetup.addAll(this.findStored(List.of(diff.name() + ".<clinit>()V")));
            }
        }
        Set<String> filled = this.findStored(this.findStarts(manifest));
        filled.removeAll(filledBySetup);
        empty.values().forEach(fields -> fields.retainAll(filled));
        empty.values().removeIf(Set::isEmpty);
        Set<String> used = empty.isEmpty() ? Set.of() : this.findUsed(empty.values());
        empty.values().forEach(fields -> fields.retainAll(used));
        return empty.entrySet().stream().filter(each -> !each.getValue().isEmpty()).map(Map.Entry::getKey).sorted()
                .toList();
    }

    private static Map<String, Integer> countMade(@Nullable MethodNode setup) {
        Map<String, Integer> counts = new HashMap<>();
        if (setup != null) {
            for (AbstractInsnNode insn : setup.instructions) {
                if (insn instanceof TypeInsnNode type && insn.getOpcode() == Opcodes.NEW) {
                    counts.merge(type.desc, 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    private List<String> findStarts(ModManifest manifest) {
        Set<String> starts = new TreeSet<>();
        manifest.entrypoints().values().forEach(entries -> entries.forEach(entry -> {
            String[] parts = entry.value().split("::", 2);
            ClassNode node = this.findNode(parts[0].replace('.', '/'));
            if (node != null) {
                node.methods.stream().filter(method -> STARTS.contains(method.name)
                        || (parts.length > 1 && method.name.equals(parts[1])))
                        .forEach(method -> starts.add(node.name + "." + method.name + method.desc));
            }
        }));
        return List.copyOf(starts);
    }

    private Set<String> findStored(List<String> starts) {
        Set<String> stored = new HashSet<>();
        this.walk(starts, (method, insn) -> {
            if (insn instanceof FieldInsnNode set && insn.getOpcode() == Opcodes.PUTFIELD && !isNullBefore(insn)) {
                stored.add(this.findOwner(set) + "." + set.name + " " + set.desc);
            }
        });
        return stored;
    }

    private Set<String> walk(List<String> starts, BiConsumer<String, AbstractInsnNode> each) {
        Set<String> seen = new HashSet<>();
        Deque<String> waiting = new ArrayDeque<>(starts);
        while (!waiting.isEmpty()) {
            String at = waiting.poll();
            int dot = at.indexOf('.');
            ClassNode node = seen.add(at) ? this.findNode(at.substring(0, dot)) : null;
            MethodNode method = node == null ? null : findMethod(node, at.substring(dot + 1));
            if (node == null) {
                continue;
            }
            if (method == null) {
                waiting.add(node.superName + at.substring(dot));
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                each.accept(at, insn);
                if (insn instanceof MethodInsnNode call) {
                    this.follow(call.owner, call.name + call.desc, waiting);
                } else if (insn instanceof InvokeDynamicInsnNode dynamic
                        && nextReal(insn) instanceof MethodInsnNode taker && taker.owner.startsWith("java/")) {
                    for (Object argument : dynamic.bsmArgs) {
                        if (argument instanceof Handle handle) {
                            this.follow(handle.getOwner(), handle.getName() + handle.getDesc(), waiting);
                        }
                    }
                }
            }
        }
        return seen;
    }

    private void follow(String owner, String member, Deque<String> waiting) {
        if (!this.incoming.containsKey(owner + ".class")) {
            return;
        }
        waiting.add(owner + "." + member);
        if (!member.startsWith("<")) {
            this.madeWith.getOrDefault(member, List.of()).forEach(name -> waiting.add(name + "." + member));
        }
    }

    private Set<String> findUsed(Iterable<Set<String>> fields) {
        Set<String> keys = new HashSet<>();
        Set<String> names = new HashSet<>();
        fields.forEach(each -> each.forEach(key -> {
            keys.add(key);
            names.add(key.substring(key.indexOf('.') + 1, key.indexOf(' ')));
        }));
        Set<String> used = new HashSet<>();
        Set<String> asked = new HashSet<>();
        this.incoming.forEach((path, bytes) -> {
            if (!path.endsWith(".class") || path.startsWith("META-INF/") || !StaticReads.hasName(bytes, names)) {
                return;
            }
            ClassNode node = this.findNode(path.substring(0, path.length() - ".class".length()));
            if (node == null) {
                return;
            }
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof FieldInsnNode read && insn.getOpcode() == Opcodes.GETFIELD) {
                        String key = this.findOwner(read) + "." + read.name + " " + read.desc;
                        if (keys.contains(key)) {
                            (StaticReads.takesNull(read) ? asked : used).add(key);
                        }
                    }
                }
            }
        });
        used.removeAll(asked);
        return used;
    }

    private String findOwner(FieldInsnNode insn) {
        for (ClassNode node = this.findNode(insn.owner); node != null; node = this.findNode(node.superName)) {
            if (node.fields.stream().anyMatch(each -> each.name.equals(insn.name) && each.desc.equals(insn.desc))) {
                return node.name;
            }
        }
        return insn.owner;
    }

    private @Nullable ClassNode findNode(@Nullable String name) {
        if (name == null || !this.incoming.containsKey(name + ".class")) {
            return null;
        }
        return this.nodes.computeIfAbsent(name, each -> ClassNodes.read(
                Objects.requireNonNull(this.incoming.get(each + ".class")),
                ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES));
    }

    private static @Nullable MethodNode findMethod(ClassNode node, String member) {
        for (MethodNode method : node.methods) {
            if (member.equals(method.name + method.desc)) {
                return method;
            }
        }
        return null;
    }

    private static boolean isNullBefore(AbstractInsnNode insn) {
        AbstractInsnNode before = insn.getPrevious();
        while (before != null && before.getOpcode() < 0) {
            before = before.getPrevious();
        }
        return before != null && before.getOpcode() == Opcodes.ACONST_NULL;
    }

    private static @Nullable AbstractInsnNode nextReal(AbstractInsnNode insn) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }
}
