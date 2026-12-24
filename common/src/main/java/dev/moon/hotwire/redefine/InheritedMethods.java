package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;

final class InheritedMethods {
    private InheritedMethods() {
    }

    static Set<String> find(@Nullable String superName, Function<String, byte @Nullable []> mixedOf) {
        Set<String> found = new HashSet<>();
        String at = superName;
        while (at != null && !at.equals("java/lang/Object")) {
            byte[] bytes = mixedOf.apply(at);
            if (bytes == null) {
                break;
            }
            ClassHeader header = ClassHeader.of(bytes);
            for (ClassHeader.Member method : header.methods()) {
                if ((method.access() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0) {
                    found.add(method.name() + method.desc());
                }
            }
            at = header.superName();
        }
        return found;
    }

    static Set<String> findProtectedStatics(String target, @Nullable String superName,
            Function<String, byte @Nullable []> anyClass) {
        Set<String> found = new HashSet<>();
        List<String> names = new ArrayList<>(List.of(target));
        String at = superName;
        while (at != null && !at.startsWith("java/")) {
            byte[] bytes = anyClass.apply(at);
            if (bytes == null) {
                break;
            }
            names.add(at);
            ClassHeader header = ClassHeader.of(bytes);
            if (!getPackageOf(at).equals(getPackageOf(target))) {
                List<ClassHeader.Member> members = new ArrayList<>(header.fields());
                members.addAll(header.methods());
                for (ClassHeader.Member member : members) {
                    if ((member.access() & Opcodes.ACC_STATIC) != 0 && (member.access() & Opcodes.ACC_PROTECTED) != 0) {
                        names.forEach(name -> found.add(name + "." + member.name() + member.desc()));
                    }
                }
            }
            at = header.superName();
        }
        return found;
    }

    static String getPackageOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash);
    }

    static Set<String> findBelow(List<String> interfaces, @Nullable String superName, String duck,
            Function<String, byte @Nullable []> anyClass) {
        Deque<String> queue = new ArrayDeque<>(interfaces);
        String at = superName;
        while (at != null && !at.equals("java/lang/Object")) {
            byte[] bytes = anyClass.apply(at);
            if (bytes == null) {
                break;
            }
            ClassHeader header = ClassHeader.of(bytes);
            queue.addAll(header.interfaces());
            at = header.superName();
        }
        Set<String> found = new HashSet<>();
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            String type = queue.poll();
            byte[] bytes = seen.add(type) ? anyClass.apply(type) : null;
            if (bytes == null) {
                continue;
            }
            ClassHeader header = ClassHeader.of(bytes);
            queue.addAll(header.interfaces());
            if (type.equals(duck) || !isBelow(type, duck, anyClass, new HashSet<>())) {
                continue;
            }
            for (ClassHeader.Member method : header.methods()) {
                if ((method.access() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0) {
                    found.add(method.name() + method.desc());
                }
            }
        }
        return found;
    }

    private static boolean isBelow(String type, String duck, Function<String, byte @Nullable []> anyClass,
            Set<String> seen) {
        byte[] bytes = seen.add(type) ? anyClass.apply(type) : null;
        if (bytes == null) {
            return false;
        }
        for (String parent : ClassHeader.of(bytes).interfaces()) {
            if (parent.equals(duck) || isBelow(parent, duck, anyClass, seen)) {
                return true;
            }
        }
        return false;
    }
}
