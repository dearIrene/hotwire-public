package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;

public final class OpenGameClasses implements ClassFileTransformer {
    private static final Set<String> OPENED = ConcurrentHashMap.newKeySet();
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
        byte[] opened = OPENED.contains(internalName) ? open(bytes) : null;
        return opened == null ? bytes : opened;
    }

    @Override
    @SuppressWarnings("ReferenceEquality")
    public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String name,
            @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
        if (name == null || loader != this.game || name.startsWith(OWN) || !isGames(name)
                || (redefining != null && !OPENED.contains(name))) {
            return null;
        }
        byte[] opened = open(bytes);
        if (opened != null) {
            OPENED.add(name);
        }
        return opened;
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
        int at = findAccessAt(bytes);
        int access = readShort(bytes, at);
        if ((access & Opcodes.ACC_FINAL) == 0 || (access & Opcodes.ACC_PUBLIC) == 0
                || (access & Opcodes.ACC_ENUM) != 0
                || "java/lang/Record".equals(ClassHeader.of(bytes).superName())) {
            return null;
        }
        byte[] opened = bytes.clone();
        int left = access & ~Opcodes.ACC_FINAL;
        opened[at] = (byte) (left >>> 8);
        opened[at + 1] = (byte) left;
        return opened;
    }

    private static int findAccessAt(byte[] bytes) {
        int count = readShort(bytes, 8);
        int at = 10;
        int entry = 1;
        while (entry < count) {
            switch (bytes[at]) {
                case 1 -> at += 3 + readShort(bytes, at + 1);
                case 5, 6 -> {
                    at += 9;
                    entry++;
                }
                case 7, 8, 16, 19, 20 -> at += 3;
                case 15 -> at += 4;
                default -> at += 5;
            }
            entry++;
        }
        return at;
    }

    private static int readShort(byte[] bytes, int at) {
        return ((bytes[at] & 0xFF) << 8) | (bytes[at + 1] & 0xFF);
    }
}
