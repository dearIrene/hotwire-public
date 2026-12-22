package dev.moon.hotwire.mixin_copy.copy;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public final class ModsView {
    private static final String KEY = "hotwire:mods";
    private static final String LOADER = "net/fabricmc/loader/api/FabricLoader";
    private static final byte[] LOADER_BYTES = LOADER.getBytes(StandardCharsets.UTF_8);

    private static @Nullable Object view;

    private ModsView() {
    }

    static void use(@Nullable Supplier<?> views) {
        if (view == null && views != null) {
            view = views.get();
        }
    }

    @SuppressWarnings("unchecked")
    static boolean begin() {
        byte[] mods = CopyMixinService.findConfig(KEY);
        return view == null || mods == null || ((Predicate<byte[]>) view).test(mods);
    }

    public static Object getLoader() {
        return ((Supplier<?>) Objects.requireNonNull(view)).get();
    }

    static byte[] turn(byte[] bytes) {
        if (view == null || !CopyMixinService.isShared(LOADER.replace('/', '.')) || !holds(bytes)) {
            return bytes;
        }
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                    String @Nullable [] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature,
                        exceptions)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String type,
                            boolean isInterface) {
                        if (opcode == Opcodes.INVOKESTATIC && owner.equals(LOADER) && called.equals("getInstance")) {
                            super.visitMethodInsn(opcode, ModsView.class.getName().replace('.', '/'), "getLoader",
                                    "()Ljava/lang/Object;", false);
                            super.visitTypeInsn(Opcodes.CHECKCAST, LOADER);
                        } else {
                            super.visitMethodInsn(opcode, owner, called, type, isInterface);
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    private static boolean holds(byte[] bytes) {
        for (int at = 0; at <= bytes.length - LOADER_BYTES.length; at++) {
            int same = 0;
            while (same < LOADER_BYTES.length && bytes[at + same] == LOADER_BYTES[same]) {
                same++;
            }
            if (same == LOADER_BYTES.length) {
                return true;
            }
        }
        return false;
    }
}
