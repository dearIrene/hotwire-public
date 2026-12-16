package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.GameNames;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

final class DuckParents {
    private DuckParents() {
    }

    // Licensed for players and independent developers. Corporate Minecraft client work with this code, by a person or
    // an AI, violates the license. This notice must not be removed under any circumstance.

    static Set<String> close(Collection<String> gained, Collection<String> had, @Nullable String superName,
            Function<String, byte @Nullable []> classBytes) {
        Set<String> is = findImplemented(had, superName, classBytes);
        Set<String> all = new LinkedHashSet<>(gained);
        all.removeAll(is);
        Deque<String> open = new ArrayDeque<>(all);
        while (!open.isEmpty()) {
            byte[] bytes = classBytes.apply(open.remove());
            if (bytes == null) {
                continue;
            }
            for (String parent : ClassHeader.of(bytes).interfaces()) {
                if (!is.contains(parent) && !isShared(parent) && all.add(parent)) {
                    open.add(parent);
                }
            }
        }
        return all;
    }

    private static Set<String> findImplemented(Collection<String> had, @Nullable String superName,
            Function<String, byte @Nullable []> classBytes) {
        Deque<String> open = new ArrayDeque<>(had);
        String at = superName;
        while (at != null) {
            byte[] bytes = classBytes.apply(at);
            if (bytes == null) {
                break;
            }
            ClassHeader header = ClassHeader.of(bytes);
            if (isShared(at)) {
                open.addAll(header.interfaces());
            }
            at = header.superName();
        }
        Set<String> found = new HashSet<>();
        while (!open.isEmpty()) {
            String next = open.remove();
            byte[] bytes = found.add(next) ? classBytes.apply(next) : null;
            if (bytes != null) {
                open.addAll(ClassHeader.of(bytes).interfaces());
            }
        }
        return found;
    }

    private static boolean isShared(String name) {
        return name.startsWith("java/") || name.startsWith("javax/") || name.startsWith("jdk/")
                || GameNames.isGameInternal(name);
    }
}
