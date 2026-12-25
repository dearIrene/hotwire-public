package dev.moon.hotwire.redefine;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SetupHandlerStatics {
    private static final Logger LOGGER = LoggerFactory.getLogger(SetupHandlerStatics.class);

    private static final SetupHandlerStatics NOTES = new SetupHandlerStatics();

    record Read(String target, String owner, String field, String mod) {
    }

    private final Set<Read> waiting = new LinkedHashSet<>();
    private final Set<Read> noted = new LinkedHashSet<>();
    private volatile IdentityHashMap<Object, String> found = new IdentityHashMap<>();
    private volatile Predicate<Class<?>> initialized = type -> false;

    private volatile Function<String, @Nullable Class<?>> loadedClass = name -> null;

    private volatile boolean changed;

    private SetupHandlerStatics() {
    }

    static void note(ClassNode node, MethodInsnNode call, String mod) {
        Objects.requireNonNull(Read.class);
        synchronized (NOTES) {
            for (MethodNode method : node.methods) {
                if (method.name.equals(call.name) && method.desc.equals(call.desc)) {
                    NOTES.noteReads(node.name, method, mod);
                }
            }
        }
    }

    private void noteReads(String target, MethodNode method, String mod) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETSTATIC
                    && !read.owner.equals(target) && (read.desc.charAt(0) == 'L' || read.desc.charAt(0) == '[')) {
                Read one = new Read(target, read.owner, read.name, mod);
                if (this.noted.add(one)) {
                    this.waiting.add(one);
                    this.changed = true;
                }
            }
        }
    }

    static List<Read> findNoted(String target) {
        synchronized (NOTES) {
            List<Read> found = new ArrayList<>();
            for (Read one : NOTES.noted) {
                if (one.target().equals(target)) {
                    found.add(one);
                }
            }
            return found;
        }
    }

    static void restore(List<Read> reads) {
        synchronized (NOTES) {
            for (Read one : reads) {
                if (NOTES.noted.add(one)) {
                    NOTES.waiting.add(one);
                    NOTES.changed = true;
                }
            }
        }
    }

    public static void useCheck(Predicate<Class<?>> check) {
        NOTES.initialized = check;
        NOTES.changed = true;
    }

    public static void findClassesWith(Function<String, @Nullable Class<?>> finder) {
        NOTES.loadedClass = finder;
        NOTES.changed = true;
    }

    public static void lookUp() {
        NOTES.lookUpWaiting();
    }

    public static @Nullable String findOwner(Object value) {
        if (NOTES.changed) {
            lookUp();
        }
        IdentityHashMap<Object, String> now = NOTES.found;
        return now.isEmpty() ? null : now.get(value);
    }

    public static Set<Class<?>> findClassesHanded() {
        lookUp();
        Set<Class<?>> types = new HashSet<>();
        NOTES.found.keySet().forEach(value -> types.add(value.getClass()));
        return types;
    }

    private void lookUpWaiting() {
        List<Read> asked;
        synchronized (this) {
            this.changed = false;
            if (this.waiting.isEmpty()) {
                return;
            }
            asked = new ArrayList<>(this.waiting);
        }
        IdentityHashMap<Object, String> handed = new IdentityHashMap<>();
        List<Read> done = new ArrayList<>();
        for (Read one : asked) {
            Class<?> target = this.findLoaded(one.target());
            Class<?> owner = target == null ? null : this.findLoaded(one.owner());
            if (target == null || owner == null || !this.initialized.test(target) || !this.initialized.test(owner)) {
                continue;
            }

            String mod = Tripwire.findOwner(owner);
            if (mod == null) {
                continue;
            }
            done.add(one);
            Object value = mod.equals(one.mod()) ? readStatic(owner, one.field()) : null;
            if (value != null && !isShared(value, one.mod())) {
                handed.put(value, one.mod());
                LOGGER.debug("[Hotwire] {}.{} is {}'s, handed to the game by its handler in {}'s setup", one.owner(),
                        one.field(), one.mod(), one.target());
            }
        }
        if (done.isEmpty()) {
            return;
        }
        synchronized (this) {
            done.forEach(this.waiting::remove);
            IdentityHashMap<Object, String> next = new IdentityHashMap<>(this.found);
            next.putAll(handed);
            this.found = next;
        }
    }

    private static boolean isShared(Object value, String mod) {
        if (value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Character || value instanceof Class<?>) {
            return true;
        }
        return value instanceof Enum<?> constant && !mod.equals(Tripwire.findOwner(constant.getDeclaringClass()));
    }

    private @Nullable Class<?> findLoaded(String internalName) {
        return this.loadedClass.apply(internalName.replace('/', '.'));
    }

    private static @Nullable Object readStatic(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            if (!Modifier.isStatic(field.getModifiers())) {
                return null;
            }
            field.setAccessible(true);
            return field.get(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }
}
