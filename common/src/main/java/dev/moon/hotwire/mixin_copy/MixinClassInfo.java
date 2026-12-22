package dev.moon.hotwire.mixin_copy;

import dev.moon.hotwire.classfile.Refmap;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

public record MixinClassInfo(Set<String> types, Set<String> written, Set<String> interfaces, String superName,
        boolean isInterface, Set<String> coerced) {
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String COERCE = "Lorg/spongepowered/asm/mixin/injection/Coerce;";

    public MixinClassInfo {
        types = Set.copyOf(types);
        written = Set.copyOf(written);
        interfaces = Set.copyOf(interfaces);
        coerced = Set.copyOf(coerced);
    }

    public static MixinClassInfo read(byte[] bytes) {
        Set<String> types = new HashSet<>();
        Set<String> written = new HashSet<>();
        Set<String> coerced = new HashSet<>();
        ClassReader reader = new ClassReader(bytes);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return MIXIN.equals(descriptor) ? new Targets(types, written) : null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                    String @Nullable [] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public @Nullable AnnotationVisitor visitParameterAnnotation(int at, String annotation,
                            boolean visible) {
                        if (COERCE.equals(annotation)) {
                            coerced.add(Type.getArgumentTypes(descriptor)[at].getClassName());
                        }
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Set<String> interfaces = new HashSet<>();
        for (String face : reader.getInterfaces()) {
            interfaces.add(face.replace('/', '.'));
        }

        String parent = reader.getSuperName();
        return new MixinClassInfo(types, written, interfaces, parent == null ? "java.lang.Object"
                : parent.replace('/', '.'), (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0, coerced);
    }

    public Set<String> getTargets(String mixin, Refmap refmap) {
        if (this.written.isEmpty()) {
            return this.types;
        }
        Set<String> targets = new HashSet<>(this.types);
        this.written.forEach(name -> targets.add(refmap.getTarget(mixin, name)));
        return targets;
    }

    public static Set<String> readNamed(byte[] bytes) {
        Set<String> named = new HashSet<>();

        ClassVisitor everything = new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                    String @Nullable [] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        return new AnnotationVisitor(Opcodes.ASM9) { };
                    }
                };
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, @Nullable String signature,
                    @Nullable Object value) {
                return new FieldVisitor(Opcodes.ASM9) { };
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return new AnnotationVisitor(Opcodes.ASM9) { };
            }
        };
        new ClassReader(bytes).accept(new ClassRemapper(everything, new Remapper() {
            @Override
            public String map(String internalName) {
                named.add(internalName);
                return internalName;
            }
        }), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return named;
    }

    private static final class Targets extends AnnotationVisitor {
        private final Set<String> types;
        private final Set<String> written;

        Targets(Set<String> types, Set<String> written) {
            super(Opcodes.ASM9);
            this.types = types;
            this.written = written;
        }

        @Override
        public @Nullable AnnotationVisitor visitArray(String name) {
            return "value".equals(name) || "targets".equals(name) ? this : null;
        }

        @Override
        public void visit(@Nullable String name, Object value) {
            if (value instanceof Type type) {
                this.types.add(type.getInternalName());
            } else if (value instanceof String target && !target.isBlank()) {
                this.written.add(target);
            }
        }
    }
}
