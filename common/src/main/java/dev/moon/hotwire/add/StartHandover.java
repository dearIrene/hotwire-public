package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ContentScan;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class StartHandover {
    private static final int METHOD_REF = 10;
    private static final int INTERFACE_METHOD_REF = 11;
    private static final List<String> OUTSIDE = List.of("java/", "javax/", "jdk/", "net/minecraft/", "com/mojang/",
            "net/fabricmc/", "org/spongepowered/", "com/llamalad7/");

    record Found(String mod, String owner) {
    }

    private StartHandover() {
    }

    static @Nullable Found find(Collection<Map<String, byte[]>> jars, Function<String, @Nullable String> modOf,
            Function<String, Map<String, byte[]>> classesOf, Predicate<String> madeOnce) {
        Set<String> owned = new TreeSet<>();
        jars.forEach(jar -> owned.addAll(jar.keySet()));
        Map<String, Set<String>> handed = new TreeMap<>();
        jars.forEach(jar -> jar.values().forEach(bytes -> collectCalled(bytes, owned, handed)));
        Set<String> mods = new TreeSet<>();
        for (String owner : handed.keySet()) {
            String mod = modOf.apply(owner);
            if (mod != null) {
                mods.add(mod);
            }
        }
        for (String mod : mods) {
            Map<String, byte[]> classes = classesOf.apply(mod);

            Set<String> listening = new TreeSet<>();
            handed.forEach((owner, kinds) -> {
                if (kinds.stream().anyMatch(kind -> isInterface(classes.get(kind)))) {
                    listening.add(owner);
                }
            });

            classes.forEach((name, bytes) -> {
                if (!listening.isEmpty() && ClassHeader.of(bytes).interfaces().stream()
                        .anyMatch(listening::contains)) {
                    listening.add(name);
                }
            });
            for (byte[] bytes : classes.values()) {
                String into = listening.isEmpty() ? null : findStartCall(bytes, listening, madeOnce);
                if (into != null && mod.equals(modOf.apply(into))) {
                    return new Found(mod, into);
                }
            }
        }
        return null;
    }

    static @Nullable String findStartCall(byte[] bytes, Set<String> called, Predicate<String> madeOnce) {
        ClassNode node;
        try {
            node = ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException unreadable) {
            return null;
        }
        List<String> targets = ContentScan.findMixinTargets(node);
        if (targets == null || targets.stream().noneMatch(target -> madeOnce.test(target.replace('.', '/')))) {
            return null;
        }
        for (MethodNode method : node.methods) {
            if (!isConstructorHook(method)) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && called.contains(call.owner)) {
                    return call.owner;
                }
            }
        }
        return null;
    }

    private static boolean isConstructorHook(MethodNode method) {
        for (List<AnnotationNode> annotations : Arrays.asList(method.visibleAnnotations,
                method.invisibleAnnotations)) {
            if (annotations == null) {
                continue;
            }
            for (AnnotationNode annotation : annotations) {
                for (int at = 0; annotation.values != null && at + 1 < annotation.values.size(); at += 2) {
                    if ("method".equals(annotation.values.get(at))
                            && annotation.values.get(at + 1) instanceof List<?> names
                            && names.stream().anyMatch(name -> String.valueOf(name).startsWith("<init>"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isInterface(byte @Nullable [] bytes) {
        return bytes != null && (ClassHeader.of(bytes).access() & org.objectweb.asm.Opcodes.ACC_INTERFACE) != 0;
    }

    private static void collectCalled(byte[] bytes, Set<String> owned, Map<String, Set<String>> into) {
        ClassReader reader = new ClassReader(bytes);
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset <= 0) {
                continue;
            }
            int tag = reader.readByte(offset - 1);
            if (tag != METHOD_REF && tag != INTERFACE_METHOD_REF) {
                continue;
            }
            String owner = reader.readClass(offset, buffer);
            if (owned.contains(owner) || OUTSIDE.stream().anyMatch(owner::startsWith)) {
                continue;
            }

            int member = reader.getItem(reader.readUnsignedShort(offset + 2));
            String descriptor = reader.readUTF8(member + 2, buffer);
            for (Type argument : Type.getArgumentTypes(descriptor)) {
                if (argument.getSort() == Type.OBJECT && !owned.contains(argument.getInternalName())
                        && OUTSIDE.stream().noneMatch(argument.getInternalName()::startsWith)) {
                    into.computeIfAbsent(owner, key -> new TreeSet<>()).add(argument.getInternalName());
                }
            }
        }
    }
}
