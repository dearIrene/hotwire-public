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
            "java/nio/channels/CompletionHandler");
    private static final Set<String> TASK_ROOTS = Set.of("java/util/EventListener",
            "java/util/concurrent/ForkJoinTask");

    private static final Map<String, Set<String>> ASKED = new ConcurrentHashMap<>();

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
        Set<String> known = ASKED.get(internal);
        if (known != null) {
            return known;
        }
        Set<String> asked = new HashSet<>();
        Set<String> tasks = new HashSet<>();
        collect(internal, asked, tasks, new HashSet<>());
        asked.removeAll(tasks);
        Set<String> made = Set.copyOf(asked);
        ASKED.put(internal, made);
        return made;
    }

    private record Read(@Nullable String superName, List<String> interfaces, List<String> methods) {
    }

    private static @Nullable Read read(String internal) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internal + ".class")) {
            if (in == null) {
                return null;
            }
            List<String> interfaces = new ArrayList<>();
            List<String> methods = new ArrayList<>();
            @Nullable String[] above = new String[1];
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, @Nullable String signature,
                        @Nullable String superName, String @Nullable [] implemented) {
                    above[0] = superName;
                    if (implemented != null) {
                        interfaces.addAll(List.of(implemented));
                    }
                }

                @Override
                public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                        @Nullable String signature, String @Nullable [] exceptions) {
                    boolean overridable = (access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == 0
                            && (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
                    if (overridable && !name.startsWith("<")) {
                        methods.add(name + descriptor);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return new Read(above[0], interfaces, methods);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void collect(String type, Set<String> asked, Set<String> tasks, Set<String> seen) {
        if (type.equals("java/lang/Object") || !seen.add(type)) {
            return;
        }
        Read read = read(type);
        if (read == null) {
            return;
        }
        boolean task = isTask(type, new HashSet<>());
        (task ? tasks : asked).addAll(read.methods());
        if (read.superName() != null) {
            collect(read.superName(), asked, tasks, seen);
        }
        for (String one : read.interfaces()) {
            collect(one, asked, tasks, seen);
        }
    }

    private static boolean isTask(String type, Set<String> seen) {
        if (TASKS.contains(type) || TASK_ROOTS.contains(type)
                || type.substring(0, Math.max(0, type.lastIndexOf('/'))).equals("java/util/function")) {
            return true;
        }
        Read read = seen.add(type) ? read(type) : null;
        if (read == null) {
            return false;
        }
        if (read.superName() != null && isTask(read.superName(), seen)) {
            return true;
        }
        for (String one : read.interfaces()) {
            if (isTask(one, seen)) {
                return true;
            }
        }
        return false;
    }
}
