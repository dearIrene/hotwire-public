package dev.moon.hotwire.add;

import dev.moon.hotwire.jar.JarWalk;
import dev.moon.hotwire.jar.ZipBudget;
import dev.moon.hotwire.redefine.ClassBytes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public final class JoinHooks {
    private static final Set<String> JOIN_METHODS = Set.of("handleLogin", "onGameJoin", "method_11120",
            "placeNewPlayer", "onPlayerConnect", "method_14570");
    private static final byte[] MIXIN = "Lorg/spongepowered/asm/mixin/".getBytes(StandardCharsets.UTF_8);

    private static final int DEPTH = 3;

    private JoinHooks() {
    }

    public static boolean isIn(Path jar) {
        try {
            return JarWalk.walk(jar, (name, depth) -> depth < DEPTH && name.endsWith(".jar"), new ZipBudget(),
                    (name, depth, bytes) -> name.endsWith(".class") && ClassBytes.mentions(bytes.read(), MIXIN)
                            && targetsJoin(bytes.read()));
        } catch (IOException e) {
            return false;
        }
    }

    static boolean targetsJoin(byte[] bytes) {
        boolean[] found = {false};
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public @Nullable AnnotationVisitor visitArray(String part) {
                                    return !"method".equals(part) ? null : new AnnotationVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visit(String unnamed, Object value) {
                                            if (value instanceof String target && isJoin(target)) {
                                                found[0] = true;
                                            }
                                        }
                                    };
                                }
                            };
                        }
                    };
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            return false;
        }
        return found[0];
    }

    private static boolean isJoin(String target) {
        String name = target.contains(";") ? target.substring(target.lastIndexOf(';') + 1) : target;
        int open = name.indexOf('(');
        return JOIN_METHODS.contains(open < 0 ? name : name.substring(0, open));
    }
}
