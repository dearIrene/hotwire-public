package dev.moon.hotwire.redefine;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

final class JdkContracts {
    private static final Set<String> TASKS = Set.of("java/lang/Runnable", "java/util/concurrent/Callable",
            "java/lang/Thread", "java/util/TimerTask", "java/lang/reflect/InvocationHandler",
            "java/lang/Thread$UncaughtExceptionHandler", "java/util/concurrent/Flow$Subscriber",
            "java/nio/channels/CompletionHandler", "java/util/EventListener", "java/util/concurrent/ForkJoinTask");

    private record Contract(boolean task, Set<String> asked, Set<String> tasks) {
    }

    private static final Contract NONE = new Contract(false, Set.of(), Set.of());

    private static final Map<String, Contract> KNOWN = new ConcurrentHashMap<>();

    private JdkContracts() {
    }

    static Set<String> find(@Nullable String superName, List<String> interfaces) {
        Set<String> asked = Set.of();
        if (superName != null) {
            asked = join(asked, findOf(superName));
        }
        for (String one : interfaces) {
            asked = join(asked, findOf(one));
        }
        return asked;
    }

    static Set<String> find(Class<?> type) {
        Class<?> above = type.getSuperclass();
        List<String> interfaces = new ArrayList<>();
        for (Class<?> one : type.getInterfaces()) {
            interfaces.add(Type.getInternalName(one));
        }
        return find(above == null ? null : Type.getInternalName(above), interfaces);
    }

    private static Set<String> join(Set<String> some, Set<String> more) {
        if (more.isEmpty()) {
            return some;
        }
        if (some.isEmpty()) {
            return more;
        }
        Set<String> both = new HashSet<>(some);
        both.addAll(more);
        return both;
    }

    private static Set<String> findOf(String internal) {
        if (!internal.startsWith("java/") || internal.equals("java/lang/Object") || internal.equals("java/lang/Record")
                || internal.equals("java/lang/Enum")) {
            return Set.of();
        }
        return findContract(internal).asked();
    }

    private static Contract findContract(String type) {
        Contract known = KNOWN.get(type);
        if (known == null) {
            known = read(type);
            KNOWN.put(type, known);
        }
        return known;
    }

    private static Contract read(String type) {
        if (type.equals("java/lang/Object")) {
            return NONE;
        }

        boolean task = TASKS.contains(type)
                || type.substring(0, type.lastIndexOf('/') + 1).equals("java/util/function/");
        Set<String> asked = new HashSet<>();
        Set<String> tasks = new HashSet<>();
        try (InputStream in = ClassLoader.getSystemResourceAsStream(type + ".class")) {
            if (in != null) {
                ClassReader reader = new ClassReader(in);
                List<String> above = new ArrayList<>(List.of(reader.getInterfaces()));
                if (reader.getSuperName() != null) {
                    above.add(reader.getSuperName());
                }
                for (String one : above) {
                    Contract parent = findContract(one);
                    task |= parent.task();
                    asked.addAll(parent.asked());
                    tasks.addAll(parent.tasks());
                }
                (task ? tasks : asked).addAll(findOverridable(reader));
            }
        } catch (IOException | RuntimeException e) {
        }
        asked.removeAll(tasks);
        return new Contract(task, Set.copyOf(asked), Set.copyOf(tasks));
    }

    private static List<String> findOverridable(ClassReader reader) {
        List<String> methods = new ArrayList<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == 0
                        && (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0 && !name.startsWith("<")) {
                    methods.add(name + descriptor);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return methods;
    }
}
