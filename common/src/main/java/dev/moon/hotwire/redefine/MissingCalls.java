package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

final class MissingCalls {
    private static final Set<String> OBJECT = Set.of("equals(Ljava/lang/Object;)Z", "hashCode()I",
            "toString()Ljava/lang/String;", "getClass()Ljava/lang/Class;", "notify()V", "notifyAll()V", "wait()V",
            "wait(J)V", "wait(JI)V", "clone()Ljava/lang/Object;", "finalize()V");

    record MissingUse(String owner, String member, String in) {
    }

    private MissingCalls() {
    }

    static @Nullable MissingUse find(Map<String, byte[]> current, Map<String, byte[]> mixed, Predicate<String> mods,
            Predicate<String> loaded, Function<String, byte @Nullable []> shapeOf) {
        Map<String, @Nullable ClassHeader> headers = new HashMap<>();
        Function<String, @Nullable ClassHeader> headerOf = name -> headers.computeIfAbsent(name, read -> {
            byte[] bytes = mixed.containsKey(read) ? mixed.get(read) : shapeOf.apply(read);
            return bytes == null ? null : ClassHeader.of(bytes);
        });
        for (Map.Entry<String, byte[]> entry : mixed.entrySet()) {
            byte[] was = current.get(entry.getKey());
            if (was == null) {
                continue;
            }
            ClassHeader before = ClassHeader.of(was);
            Set<String> ranWith = findModsNamed(was, mods);
            MissingUse[] found = new MissingUse[1];
            new ClassReader(entry.getValue()).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                        @Nullable String signature, String @Nullable [] exceptions) {
                    if (found[0] != null || before.findMethod(name, descriptor) != null
                            || !isComing(name, mods, ranWith)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String member, String desc,
                                boolean isInterface) {
                            this.check(owner, member, desc, true);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String member, String desc) {
                            this.check(owner, member, desc, false);
                        }

                        private void check(String owner, String member, String desc, boolean method) {
                            if (found[0] == null && !owner.equals(entry.getKey()) && member.indexOf('$') < 0
                                    && isAsked(owner)
                                    && loaded.test(owner) && isMissing(owner, member, desc, method, headerOf)) {
                                found[0] = new MissingUse(owner, member + (method ? "" : ":") + desc, name);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (found[0] != null) {
                return found[0];
            }
        }
        return null;
    }

    private static Set<String> findModsNamed(byte[] bytes, Predicate<String> mods) {
        Set<String> named = new HashSet<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                for (String part : name.split("\\$", -1)) {
                    if (mods.test(part)) {
                        named.add(part);
                    }
                }
                return null;
            }
        }, ClassReader.SKIP_CODE);
        return named;
    }

    private static boolean isComing(String method, Predicate<String> mods, Set<String> ranWith) {
        for (String part : method.split("\\$", -1)) {
            if (mods.test(part) && !ranWith.contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAsked(String owner) {
        return !owner.startsWith("[") && !owner.startsWith("java/") && !owner.startsWith("javax/")
                && !owner.startsWith("jdk/") && !owner.startsWith("sun/");
    }

    static boolean isMissing(String owner, String member, String desc, boolean method,
            Function<String, @Nullable ClassHeader> headerOf) {
        if (method && OBJECT.contains(member + desc)) {
            return false;
        }
        Deque<String> left = new ArrayDeque<>();
        left.add(owner);
        Set<String> seen = new HashSet<>();
        while (!left.isEmpty()) {
            String at = left.poll();
            if (!seen.add(at) || at.equals("java/lang/Object")) {
                continue;
            }
            ClassHeader header = isAsked(at) ? headerOf.apply(at) : null;
            if (header == null) {
                return false;
            }
            if ((method ? header.findMethod(member, desc) : header.findField(member, desc)) != null) {
                return false;
            }
            if (method && member.equals("<init>")) {
                return true;
            }
            left.addAll(header.findAbove());
        }
        return true;
    }
}
