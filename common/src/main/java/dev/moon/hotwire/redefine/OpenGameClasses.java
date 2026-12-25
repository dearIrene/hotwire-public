package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.PoolStarts;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;

public final class OpenGameClasses implements ClassFileTransformer {
    private static final Set<String> OPENED = ConcurrentHashMap.newKeySet();

    private static final Set<String> MARKED = ConcurrentHashMap.newKeySet();

    private static final String MOJANG = "com/mojang/";
    private static final String OWN = "dev/moon/hotwire/";

    private static final List<String> GAME = List.of("net/minecraft/", "com/mojang/minecraft/",
            "com/mojang/rubydung/", "com/mojang/blaze3d/", "com/mojang/renderpearl/", "com/mojang/math/",
            "com/mojang/realmsclient/");

    private final ClassLoader game;

    public OpenGameClasses(ClassLoader game) {
        this.game = game;
    }

    public static boolean isOpened(String internalName) {
        return OPENED.contains(internalName);
    }

    public static byte[] reopen(String internalName, byte[] bytes) {
        byte[] opened = OPENED.contains(internalName) ? open(bytes)
                : MARKED.contains(internalName) ? markRecord(bytes) : null;
        byte[] given = opened == null ? bytes : opened;
        byte[] fields = OpenFinals.open(internalName, given, true);
        return fields == null ? given : fields;
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
            @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
        if (name == null || loader != this.game || name.startsWith(OWN)) {
            return null;
        }
        byte[] fields = OpenFinals.open(name, bytes, redefining != null);
        byte[] opened = this.openClass(name, redefining, fields == null ? bytes : fields);
        return opened == null ? fields : opened;
    }

    private byte @Nullable [] openClass(String name, @Nullable Class<?> redefining, byte[] bytes) {
        if (redefining != null && !OPENED.contains(name) && !MARKED.contains(name)) {
            return null;
        }
        byte[] opened = isGames(name) ? open(bytes) : null;
        if (opened != null) {
            OPENED.add(name);
            return opened;
        }
        byte[] marked = isGames(name) || name.startsWith(MOJANG) ? markRecord(bytes) : null;
        if (marked != null) {
            MARKED.add(name);
        }
        return marked;
    }

    private static byte @Nullable [] markRecord(byte[] bytes) {
        int[] starts = PoolStarts.take(bytes);
        try {
            int at = starts[0];
            if ((readShort(bytes, at) & Opcodes.ACC_FINAL) == 0 || !isRecord(bytes, starts)) {
                return null;
            }
            int fields = at + 8 + 2 * readShort(bytes, at + 6);
            int components = findComponents(bytes, starts, skipMembers(bytes, skipMembers(bytes, fields)));
            byte[] marked = null;
            int field = fields + 2;
            for (int left = readShort(bytes, fields); left > 0; left--) {
                int access = readShort(bytes, field);
                if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC)) == 0
                        && !isComponent(bytes, starts, components, starts[readShort(bytes, field + 2)])) {
                    marked = marked == null ? bytes.clone() : marked;
                    marked[field] = (byte) ((access | Opcodes.ACC_SYNTHETIC) >>> 8);
                }
                field = skipAttributes(bytes, field + 6);
            }
            return marked;
        } finally {
            PoolStarts.giveBack(starts);
        }
    }

    private static boolean isRecord(byte[] bytes, int[] starts) {
        int parent = readShort(bytes, starts[0] + 4);
        return parent != 0
                && PoolStarts.isText(bytes, starts[readShort(bytes, starts[parent] + 1)], "java/lang/Record");
    }

    private static int findComponents(byte[] bytes, int[] starts, int attributes) {
        int at = attributes + 2;
        for (int left = readShort(bytes, attributes); left > 0; left--) {
            if (PoolStarts.isText(bytes, starts[readShort(bytes, at)], "Record")) {
                return at + 6;
            }
            at += 6 + readInt(bytes, at + 2);
        }
        return 0;
    }

    private static boolean isComponent(byte[] bytes, int[] starts, int components, int name) {
        int at = components + 2;
        for (int left = components == 0 ? 0 : readShort(bytes, components); left > 0; left--) {
            int one = starts[readShort(bytes, at)];
            if (Arrays.equals(bytes, one, one + 3 + readShort(bytes, one + 1),
                    bytes, name, name + 3 + readShort(bytes, name + 1))) {
                return true;
            }
            at = skipAttributes(bytes, at + 4);
        }
        return false;
    }

    private static int skipMembers(byte[] bytes, int counted) {
        int at = counted + 2;
        for (int left = readShort(bytes, counted); left > 0; left--) {
            at = skipAttributes(bytes, at + 6);
        }
        return at;
    }

    static int skipAttributes(byte[] bytes, int counted) {
        int at = counted + 2;
        for (int left = readShort(bytes, counted); left > 0; left--) {
            at += 6 + readInt(bytes, at + 2);
        }
        return at;
    }

    static boolean isGames(String internalName) {
        for (String prefix : GAME) {
            if (internalName.startsWith(prefix)) {
                return true;
            }
        }
        return internalName.indexOf('/') < 0;
    }

    static byte @Nullable [] open(byte[] bytes) {
        int[] starts = PoolStarts.take(bytes);
        try {
            int at = starts[0];
            int access = readShort(bytes, at);
            if ((access & Opcodes.ACC_FINAL) == 0 || (access & Opcodes.ACC_PUBLIC) == 0
                    || (access & Opcodes.ACC_ENUM) != 0 || isRecord(bytes, starts)) {
                return null;
            }
            byte[] opened = bytes.clone();
            int left = access & ~Opcodes.ACC_FINAL;
            opened[at] = (byte) (left >>> 8);
            opened[at + 1] = (byte) left;
            return opened;
        } finally {
            PoolStarts.giveBack(starts);
        }
    }

    private static int readShort(byte[] bytes, int at) {
        return PoolStarts.readShort(bytes, at);
    }

    private static int readInt(byte[] bytes, int at) {
        return readShort(bytes, at) << Short.SIZE | readShort(bytes, at + 2);
    }
}
