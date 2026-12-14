package dev.moon.hotwire.redefine;

import dev.moon.hotwire.cache.CacheKey;
import dev.moon.hotwire.classfile.ClassHeader;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

final class Overrides {
    private static final Map<String, Optional<ClassHeader>> JDK = new ConcurrentHashMap<>();

    private static volatile @Nullable ShippedMemo memo = new ShippedMemo(name -> null, Map.of(), Map.of());

    private static final ThreadLocal<@Nullable Map<String, Long>> READS = new ThreadLocal<>();
    private static final int SKIPPED = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_ABSTRACT
            | Opcodes.ACC_NATIVE;

    private static final int NOT_CALLED = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_ABSTRACT;

    private Overrides() {
    }

    static @Nullable MethodNode findInherited(ClassNode owner, MethodNode method,
            Function<String, byte @Nullable []> classBytes) {
        if ((method.access & SKIPPED) != 0 || method.name.startsWith("<")
                || (owner.access & Opcodes.ACC_INTERFACE) != 0) {
            return null;
        }
        MethodInsnNode call = findSuperCall(owner, method.name, method.desc, classBytes);
        return call == null ? null : makeCalling(method, call);
    }

    static @Nullable MethodNode findInheritedMixed(ClassNode owner, MethodNode method,
            Function<String, byte @Nullable []> mixedOf) {
        if ((method.access & SKIPPED) != 0 || method.name.startsWith("<")
                || (owner.access & Opcodes.ACC_INTERFACE) != 0) {
            return null;
        }
        for (String type = owner.superName; type != null && !type.startsWith("java/"); ) {
            byte[] bytes = mixedOf.apply(type);
            if (bytes == null) {
                return null;
            }
            ClassHeader above = ClassHeader.of(bytes);
            ClassHeader.Member found = above.findMethod(method.name, method.desc);
            if (found != null) {
                return (found.access() & NOT_CALLED) != 0 ? null : makeCalling(method,
                        new MethodInsnNode(Opcodes.INVOKESPECIAL, owner.superName, method.name, method.desc, false));
            }
            type = above.superName();
        }
        return null;
    }

    private static MethodNode makeCalling(MethodNode method, MethodInsnNode call) {
        MethodNode body = new MethodNode(method.access, method.name, method.desc, method.signature,
                method.exceptions.toArray(String[]::new));
        body.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            body.instructions.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), slot));
            slot += argument.getSize();
        }
        body.instructions.add(call);
        body.instructions.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
        body.maxLocals = slot;
        body.maxStack = Math.max(slot, Type.getReturnType(method.desc).getSize());
        return body;
    }

    private static @Nullable MethodInsnNode findSuperCall(ClassNode owner, String name, String desc,
            Function<String, byte @Nullable []> classBytes) {
        List<String> interfaces = new ArrayList<>(owner.interfaces);
        for (String type = owner.superName; type != null; ) {
            ClassHeader node = read(type, classBytes);
            if (node == null) {
                return null;
            }
            ClassHeader.Member found = findDeclared(node, name, desc);
            if (found != null) {
                return (found.access() & NOT_CALLED) == 0
                        ? new MethodInsnNode(Opcodes.INVOKESPECIAL, owner.superName, name, desc, false) : null;
            }
            interfaces.addAll(node.interfaces());
            type = node.superName();
        }
        Map<String, List<String>> parents = new HashMap<>();
        String target = findDefault(interfaces, name, desc, classBytes, parents);
        if (target == null) {
            return null;
        }

        for (String direct : owner.interfaces) {
            if (direct.equals(target) || extendsInterface(direct, target, parents)) {
                return new MethodInsnNode(Opcodes.INVOKESPECIAL, direct, name, desc, true);
            }
        }
        return owner.superName == null ? null
                : new MethodInsnNode(Opcodes.INVOKESPECIAL, owner.superName, name, desc, false);
    }

    private static @Nullable String findDefault(List<String> interfaces, String name, String desc,
            Function<String, byte @Nullable []> classBytes, Map<String, List<String>> parents) {
        Set<String> declaring = new HashSet<>();
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(interfaces);
        while (!queue.isEmpty()) {
            String type = queue.poll();
            if (!seen.add(type)) {
                continue;
            }
            ClassHeader node = read(type, classBytes);
            if (node == null) {
                return null;
            }
            parents.put(type, node.interfaces());
            if (findDeclared(node, name, desc) != null) {
                declaring.add(type);
            }
            queue.addAll(node.interfaces());
        }
        List<String> specific = new ArrayList<>();
        for (String type : declaring) {
            boolean overridden = false;
            for (String other : declaring) {
                overridden |= !other.equals(type) && extendsInterface(other, type, parents);
            }
            if (!overridden) {
                specific.add(type);
            }
        }
        if (specific.size() != 1) {
            return null;
        }
        String target = specific.getFirst();
        ClassHeader.Member method = findDeclared(read(target, classBytes), name, desc);
        return method == null || (method.access() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) != 0 ? null : target;
    }

    static @Nullable String findDefaultDeclarer(List<String> interfaces, @Nullable String superName, String method,
            String descriptor, Function<String, byte @Nullable []> classBytes) {
        List<String> all = new ArrayList<>(interfaces);
        for (String type = superName; type != null; ) {
            ClassHeader node = read(type, classBytes);
            if (node == null || findDeclared(node, method, descriptor) != null) {
                return null;
            }
            all.addAll(node.interfaces());
            type = node.superName();
        }
        return findDefault(all, method, descriptor, classBytes, new HashMap<>());
    }

    static @Nullable String findDeclarer(String name, @Nullable String superName, String method, String descriptor,
            Function<String, byte @Nullable []> classBytes) {
        for (String type = superName; type != null; ) {
            ClassHeader node = read(type, classBytes);
            if (node == null) {
                return null;
            }
            ClassHeader.Member found = findDeclared(node, method, descriptor);
            if (found != null) {
                boolean open = (found.access() & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
                        || type.substring(0, type.lastIndexOf('/') + 1).equals(
                                name.substring(0, name.lastIndexOf('/') + 1));
                return open && (found.access() & (NOT_CALLED | Opcodes.ACC_FINAL | Opcodes.ACC_NATIVE)) == 0
                        ? type : null;
            }
            type = node.superName();
        }
        return null;
    }

    private static boolean extendsInterface(String type, String ancestor,
            Map<String, List<String>> parents) {
        for (String parent : parents.getOrDefault(type, List.of())) {
            if (parent.equals(ancestor) || extendsInterface(parent, ancestor, parents)) {
                return true;
            }
        }
        return false;
    }

    static boolean callsInherited(MethodNode method) {
        List<AbstractInsnNode> real = new ArrayList<>();
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() >= 0) {
                real.add(insn);
            }
        }
        int arguments = Type.getArgumentTypes(method.desc).length;
        if (real.size() != arguments + 3 || !(real.get(arguments + 1) instanceof MethodInsnNode call)) {
            return false;
        }
        return call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals(method.name)
                && call.desc.equals(method.desc);
    }

    private static ClassHeader.@Nullable Member findDeclared(@Nullable ClassHeader node, String name, String desc) {
        return node == null ? null : node.findMethod(name, desc);
    }

    static @Nullable ClassHeader read(String internalName, Function<String, byte @Nullable []> classBytes) {
        if (internalName.startsWith("java/")) {
            ClassHeader jdk = readJdk(internalName);
            if (jdk != null) {
                return jdk;
            }
        }
        ShippedMemo now = findMemo(classBytes);
        ClassHeader read = now == null ? null : now.headers().get(internalName);
        if (read != null) {
            noteRead(internalName);
            return read;
        }
        byte[] bytes = classBytes.apply(internalName);
        read = bytes == null ? readJdk(internalName) : ClassHeader.of(bytes);
        if (now != null && bytes != null) {
            now.headers().put(internalName, read);
        }
        return read;
    }

    static Function<String, byte @Nullable []> recordReads(Function<String, byte @Nullable []> reader) {
        return new Function<>() {
            @Override
            public byte @Nullable [] apply(String internalName) {
                byte[] bytes = reader.apply(internalName);
                Map<String, Long> reads = READS.get();
                if (reads != null && !reads.containsKey(internalName)) {
                    reads.put(internalName, hashOf(internalName, bytes, findMemo(this)));
                }
                return bytes;
            }
        };
    }

    static void noteRead(String internalName) {
        Map<String, Long> reads = READS.get();
        if (reads == null || reads.containsKey(internalName)) {
            return;
        }
        Function<String, byte @Nullable []> reader = HandlerGuards.originals;
        ShippedMemo now = findMemo(reader);
        Long hash = now == null ? null : now.hashes().get(internalName);
        reads.put(internalName, hash != null ? hash : hashOf(internalName, reader.apply(internalName), now));
    }

    static final String MOD_OF = "mod of ";

    static void noteModAsked(String internalName, @Nullable String mod) {
        Map<String, Long> reads = READS.get();
        if (reads != null) {
            reads.put(MOD_OF + internalName, hashOfMod(mod));
        }
    }

    static long hashOfMod(@Nullable String mod) {
        return mod == null ? 0 : CacheKey.of("mod of 1").add(mod).build().low() | 1;
    }

    static long readHash(String internalName) {
        Function<String, byte @Nullable []> reader = HandlerGuards.originals;
        ShippedMemo now = findMemo(reader);
        Long hash = now == null ? null : now.hashes().get(internalName);
        if (hash != null) {
            return hash;
        }

        long told = HandlerGuards.originalSums.applyAsLong(internalName);
        if (told == NO_SUM) {
            return hashOf(internalName, reader.apply(internalName), now);
        }
        if (now != null && told != 0) {
            now.hashes().put(internalName, told);
        }
        return told;
    }

    static @Nullable Map<String, Long> beginReads() {
        Map<String, Long> before = READS.get();
        READS.set(new LinkedHashMap<>());
        return before;
    }

    static Map<String, Long> endReads(@Nullable Map<String, Long> before) {
        Map<String, Long> reads = READS.get();
        if (before == null) {
            READS.remove();
        } else {
            READS.set(before);
        }
        return reads == null ? Map.of() : reads;
    }

    static final long NO_SUM = -1;

    static long sumOf(long crc, long length) {
        long sum = (crc << 32) | (length & 0xFFFF_FFFFL);
        return sum == 0 || sum == NO_SUM ? 1 : sum;
    }

    private static long hashOf(String internalName, byte @Nullable [] bytes, @Nullable ShippedMemo now) {
        if (bytes == null) {
            return 0;
        }
        Long known = now == null ? null : now.hashes().get(internalName);
        if (known != null) {
            return known;
        }
        CRC32 crc = new CRC32();
        crc.update(bytes);
        long hash = sumOf(crc.getValue(), bytes.length);
        if (now != null) {
            now.hashes().put(internalName, hash);
        }
        return hash;
    }

    private record ShippedMemo(Function<String, byte @Nullable []> reader, Map<String, ClassHeader> headers,
            Map<String, Long> hashes) {
    }

    @SuppressWarnings("ReferenceEquality")
    private static @Nullable ShippedMemo findMemo(Function<String, byte @Nullable []> reader) {
        ShippedMemo now = memo;
        if (now == null || reader != HandlerGuards.originals || now.reader() == reader) {
            return now == null || now.reader() != reader ? null : now;
        }
        synchronized (Overrides.class) {
            now = memo;
            if (now != null && now.reader() != reader) {
                now = new ShippedMemo(reader, new ConcurrentHashMap<>(), new ConcurrentHashMap<>());
                memo = now;
            }
            return now;
        }
    }

    private static @Nullable ClassHeader readJdk(String internalName) {
        return JDK.computeIfAbsent(internalName, name -> {
            try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
                return in == null ? Optional.empty() : Optional.of(ClassHeader.of(in.readAllBytes()));
            } catch (IOException e) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    static void endStart() {
        synchronized (Overrides.class) {
            memo = null;
        }
    }
}
