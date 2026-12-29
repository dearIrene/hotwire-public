package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WrappedReads {
    private static final Logger LOGGER = LoggerFactory.getLogger(WrappedReads.class);
    private static final String OWN = Type.getInternalName(WrappedReads.class);
    private static final String UNWRAP = "unwrap";
    private static final String UNWRAP_DESC = "(Ljava/lang/Object;I)Ljava/lang/Object;";
    private static final Wrap[] NONE = new Wrap[0];

    private static volatile ReadThrough[] fields = new ReadThrough[0];

    private static volatile String @Nullable [] remembered;

    private record Wrap(Class<?> wrapper, FieldSlots.Slot inner, String mod) {
    }

    private static final class ReadThrough {
        private final String owner;
        private final String field;
        private volatile Wrap[] wraps = NONE;

        private volatile Wrap[] known = NONE;

        private ReadThrough(String owner, String field) {
            this.owner = owner;
            this.field = field;
        }
    }

    private WrappedReads() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static @Nullable Object unwrap(@Nullable Object value, int number) {
        ReadThrough[] all = fields;
        if (value == null || number >= all.length) {
            return value;
        }
        for (Wrap wrap : all[number].wraps) {
            if (value.getClass() == wrap.wrapper()) {
                try {
                    Object inner = wrap.inner().get(value);
                    return inner == null ? value : inner;
                } catch (IllegalAccessException | RuntimeException e) {
                    return value;
                }
            }
        }
        return value;
    }

    public static boolean hasKind(Class<?> type) {
        return type != Object.class;
    }

    public static synchronized boolean note(FieldSlots.Slot field, Class<?> wrapper, FieldSlots.Slot inner,
            String mod) {
        String owner = Type.getInternalName(field.getDeclaringClass());
        String key = field.getName() + Type.getDescriptor(field.getType());
        ReadThrough[] all = fields;
        ReadThrough found = null;
        for (ReadThrough one : all) {
            if (one.owner.equals(owner) && one.field.equals(key)) {
                found = one;
            }
        }
        boolean added = found == null;
        if (found == null) {
            found = new ReadThrough(owner, key);
            all = Arrays.copyOf(all, all.length + 1);
            all[all.length - 1] = found;
        }
        Wrap made = new Wrap(wrapper, inner, mod);
        if (!holds(found.wraps, wrapper)) {
            found.wraps = append(found.wraps, made);
        }
        if (!holds(found.known, wrapper)) {
            found.known = append(found.known, made);
            LOGGER.info("[Hotwire] {}.{} is read through {}'s {} while it is off", field.getDeclaringClass()
                    .getName(), field.getName(), mod, wrapper.getName());
            remember(field, made);
        }

        fields = all;
        return added;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean holds(Wrap[] wraps, Class<?> wrapper) {
        for (Wrap wrap : wraps) {
            if (wrap.wrapper() == wrapper) {
                return true;
            }
        }
        return false;
    }

    private static Wrap[] append(Wrap[] wraps, Wrap one) {
        Wrap[] longer = Arrays.copyOf(wraps, wraps.length + 1);
        longer[wraps.length] = one;
        return longer;
    }

    public static synchronized void armFor(ClassRebuilder rebuilder, Collection<String> mods) {
        for (ReadThrough one : fields) {
            for (Wrap wrap : one.known) {
                if (mods.contains(wrap.mod()) && !holds(one.wraps, wrap.wrapper())) {
                    one.wraps = append(one.wraps, wrap);
                }
            }
        }
        List<Class<?>> holders = new ArrayList<>();
        for (String line : readRemembered()) {
            String[] parts = line.split(" ", -1);
            if (parts.length != REMEMBERED_PARTS || !mods.contains(parts[5])) {
                continue;
            }
            try {
                ClassLoader loader = WrappedReads.class.getClassLoader();
                Field field = Class.forName(parts[0], false, loader).getDeclaredField(parts[1]);

                if (!hasKind(field.getType())) {
                    continue;
                }
                Field inner = Class.forName(parts[3], false, loader).getDeclaredField(parts[4]);
                inner.setAccessible(true);
                if (note(FieldSlots.Slot.of(field), Class.forName(parts[2], false, loader), FieldSlots.Slot.of(inner),
                        parts[5])) {
                    holders.add(field.getDeclaringClass());
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                LOGGER.debug("[Hotwire] {} is not read through: {}", line, e.toString());
            }
        }
        guardRunning(rebuilder, holders);
    }

    private static final int REMEMBERED_PARTS = 6;

    private static Path findRemembered() {
        return FabricLoader.getInstance().getGameDir().resolve("hotwire").resolve("wrapped-reads.txt");
    }

    private static String[] readRemembered() {
        String[] known = remembered;
        if (known == null) {
            try {
                Path file = findRemembered();
                known = Files.exists(file) ? Files.readAllLines(file).toArray(String[]::new) : new String[0];
            } catch (IOException | RuntimeException e) {
                known = new String[0];
            }
            remembered = known;
        }
        return known;
    }

    private static void remember(FieldSlots.Slot field, Wrap wrap) {
        String line = String.join(" ", field.getDeclaringClass().getName(), field.getName(),
                wrap.wrapper().getName(), wrap.inner().getDeclaringClass().getName(), wrap.inner().getName(),
                wrap.mod());
        String[] known = readRemembered();
        if (Arrays.asList(known).contains(line)) {
            return;
        }
        String[] more = Arrays.copyOf(known, known.length + 1);
        more[known.length] = line;
        remembered = more;
        try {
            Path file = findRemembered();
            Files.createDirectories(file.getParent());
            Files.write(file, Arrays.asList(more));
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("[Hotwire] what was read through is not remembered: {}", e.toString());
        }
    }

    public static synchronized void release(Collection<String> mods) {
        for (ReadThrough one : fields) {
            Wrap[] left = NONE;
            for (Wrap wrap : one.wraps) {
                if (!mods.contains(wrap.mod())) {
                    left = Arrays.copyOf(left, left.length + 1);
                    left[left.length - 1] = wrap;
                }
            }
            if (left.length != one.wraps.length) {
                one.wraps = left;
            }
        }
    }

    static synchronized void releaseAll() {
        for (ReadThrough one : fields) {
            one.wraps = NONE;
        }
    }

    @SuppressWarnings("ReferenceEquality")
    public static void guardRunning(ClassRebuilder rebuilder, Collection<Class<?>> holders) {
        Map<Class<?>, byte[]> made = new LinkedHashMap<>();
        for (Class<?> holder : holders) {
            String name = Type.getInternalName(holder);
            byte[] running = rebuilder.findRunning(name);
            if (running == null) {
                LOGGER.info("[Hotwire] {} is not known as it runs: its reads stay as they are", name);
            }
            byte[] guarded = running == null ? null : guard(name, running);
            if (guarded != null && guarded != running) {
                made.put(holder, guarded);
            }
        }
        if (made.isEmpty()) {
            return;
        }
        try {
            rebuilder.redefine(made);
            LOGGER.info("[Hotwire] {} read through the off mod's wrappers now", made.keySet());
        } catch (RebuildException | RuntimeException e) {
            LOGGER.warn("[Hotwire] {} keep reading the off mod's wrappers as they are", made.keySet(), e);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    static ClassSplit.Result guard(String owner, ClassSplit.Result split) {
        byte[] target = guard(owner, split.target());
        byte[] sidecar = split.sidecar().length == 0 ? split.sidecar() : guard(owner, split.sidecar());
        if (target == split.target() && sidecar == split.sidecar()) {
            return split;
        }
        return new ClassSplit.Result(target, sidecar, split.moved(), split.stubbed(), split.ducks(),
                split.fieldHolder(), split.movedInstance(), split.rehashes());
    }

    static byte[] guard(String owner, byte[] bytes) {
        ReadThrough[] all = fields;
        Map<String, Integer> numbers = new HashMap<>();
        for (int number = 0; number < all.length; number++) {
            if (all[number].owner.equals(owner)) {
                numbers.put(all[number].field, number);
            }
        }
        if (numbers.isEmpty()) {
            return bytes;
        }
        ClassNode node = ClassNodes.read(bytes, 0);
        boolean changed = false;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (!(insn instanceof FieldInsnNode read) || read.getOpcode() != Opcodes.GETFIELD
                        || !read.owner.equals(owner)) {
                    continue;
                }
                Integer number = numbers.get(read.name + read.desc);
                if (number == null || isGuarded(read)) {
                    continue;
                }
                InsnList check = new InsnList();
                check.add(new LdcInsnNode(number));
                check.add(new MethodInsnNode(Opcodes.INVOKESTATIC, OWN, UNWRAP, UNWRAP_DESC, false));
                check.add(new TypeInsnNode(Opcodes.CHECKCAST, Type.getType(read.desc).getInternalName()));
                method.instructions.insert(read, check);
                changed = true;
            }
        }
        if (!changed) {
            return bytes;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean isGuarded(FieldInsnNode read) {
        AbstractInsnNode number = read.getNext();
        return number instanceof LdcInsnNode && number.getNext() instanceof MethodInsnNode call
                && call.owner.equals(OWN) && call.name.equals(UNWRAP);
    }
}
