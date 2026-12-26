package dev.moon.hotwire.registration;

import dev.moon.hotwire.jvm.JvmAccess;
import dev.moon.hotwire.rebuild.ConstantPools;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.Linker;
import java.lang.annotation.Annotation;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

public final class MergedMembers {
    private static final Pattern MERGED_LAMBDA = Pattern.compile("^(?:md|fd)[0-9a-f]{6}[$]([^$]+)[$]");
    private static final String MIXIN_MERGED = "org.spongepowered.asm.mixin.transformer.meta.MixinMerged";
    private static final String MIXIN_MERGED_DESC = "L" + MIXIN_MERGED.replace('.', '/') + ";";

    private static final String MERGED_ASIDE_DESC = "Ldev/moon/hotwire/redefine/MergedOnceFrom;";

    private static final String MOVED_BODY = "$site$body";

    private static volatile @Nullable ConstantPools pools;
    private static boolean asked;

    private MergedMembers() {
    }

    public static @Nullable String findMergedMod(Method method) {
        String mixin = findMixinOf(method);
        if (mixin != null) {
            return Linker.findMixinOwner(mixin.replace('.', '/'));
        }
        return findMergedModByName(method.getName());
    }

    static final class Marks {
        private final String[] names;
        private final String[] descs;
        private final String[] marks;

        private Marks(List<String> names, List<String> descs, List<String> marks) {
            this.names = names.toArray(String[]::new);
            this.descs = descs.toArray(String[]::new);
            this.marks = marks.toArray(String[]::new);
        }

        @Nullable String findModOfEvery(String name) {
            String mod = null;
            for (int at = 0; at < this.names.length; at++) {
                if (!this.names[at].equals(name)) {
                    continue;
                }
                String owner = this.marks[at].isEmpty() ? null
                        : Linker.findMixinOwner(this.marks[at].replace('.', '/'));
                if (owner == null || (mod != null && !mod.equals(owner))) {
                    return null;
                }
                mod = owner;
            }
            return mod;
        }

        String findMarkOf(String name) {
            for (int at = 0; at < this.names.length; at++) {
                if (this.names[at].equals(name) && !this.marks[at].isEmpty()) {
                    return this.marks[at];
                }
            }
            return "";
        }

        String descAt(int at) {
            return this.descs[at];
        }

        int size() {
            return this.names.length;
        }

        String nameAt(int at) {
            return this.names[at];
        }

        String markAt(int at) {
            return this.marks[at];
        }

        static Marks read(byte[] declaring) {
            List<String> names = new ArrayList<>();
            List<String> descs = new ArrayList<>();
            List<String> marks = new ArrayList<>();
            new ClassReader(declaring).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String methodDesc,
                        @Nullable String signature, String @Nullable [] exceptions) {
                    int at = marks.size();
                    names.add(method);
                    descs.add(methodDesc);
                    marks.add("");
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public @Nullable AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                            return !visible || !(annotation.equals(MIXIN_MERGED_DESC)
                                    || annotation.equals(MERGED_ASIDE_DESC)) ? null
                                    : new AnnotationVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visit(@Nullable String element, Object value) {
                                            if ("mixin".equals(element)) {
                                                marks.set(at, String.valueOf(value));
                                            }
                                        }
                                    };
                        }
                    };
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return new Marks(names, descs, marks);
        }

        @Nullable String findMergedMod(String name, String desc) {
            String exact = null;
            String first = null;
            for (int at = 0; at < this.names.length; at++) {
                if (!this.names[at].equals(name)) {
                    continue;
                }
                if (this.descs[at].equals(desc)) {
                    exact = exact != null ? exact : this.marks[at];
                } else {
                    first = first != null ? first : this.marks[at];
                }
            }
            String mixin = exact != null ? exact : first;
            if (mixin == null) {
                return null;
            }
            if (mixin.isEmpty() && name.endsWith(MOVED_BODY)) {
                mixin = this.findMarkOf(nameOfMember(name));
            }
            return mixin.isEmpty() ? findMergedModByName(name) : Linker.findMixinOwner(mixin.replace('.', '/'));
        }
    }

    private static volatile @Nullable Map<Class<?>, Optional<Marks>> lookMarks;

    static void beginLook() {
        lookMarks = new ConcurrentHashMap<>();
    }

    static void endLook() {
        lookMarks = null;
    }

    static @Nullable Marks findMarks(Class<?> declaring) {
        Map<Class<?>, Optional<Marks>> during = lookMarks;
        return during == null ? readMarks(declaring).orElse(null)
                : during.computeIfAbsent(declaring, MergedMembers::readMarks).orElse(null);
    }

    private static Optional<Marks> readMarks(Class<?> declaring) {
        byte[] bytes = Fields.findRunningBytes(declaring);
        try {
            return bytes == null ? Optional.empty() : Optional.of(Marks.read(bytes));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public static @Nullable String findMergedModOf(Class<?> type, String method) {
        String named = findMergedModByName(method);
        if (named != null) {
            return named;
        }

        String internal = type.getName().replace('.', '/');
        if (HandlerGuards.isWritten(internal) && HandlerGuards.getPresentMixins(internal).isEmpty()) {
            return null;
        }
        Marks marks = findMarks(type);
        return marks == null ? null : marks.findModOfEvery(method);
    }

    public static String nameOfMember(String method) {
        return method.endsWith(MOVED_BODY) ? method.substring(0, method.length() - MOVED_BODY.length()) : method;
    }

    public static @Nullable String findMergedModByName(String name) {
        Matcher lambda = MERGED_LAMBDA.matcher(name);
        return lambda.find() ? lambda.group(1) : HandlerGuards.findModInHandlerName(name);
    }

    public static @Nullable String findMergedMod(Field field) {
        String mixin = findMixinOf(field);
        return mixin == null ? null : Linker.findMixinOwner(mixin.replace('.', '/'));
    }

    public static @Nullable String findModOfMixin(String mixin) {
        return Linker.findMixinOwner(mixin.replace('.', '/'));
    }

    public static @Nullable String findMixinOf(AnnotatedElement member) {
        ConstantPools opened = open();
        String marked = opened == null ? null : opened.findAnnotationString(member, MIXIN_MERGED_DESC, "mixin");
        if (marked != null) {
            return marked.isEmpty() ? null : marked;
        }
        for (Annotation annotation : member.getDeclaredAnnotations()) {
            if (annotation.annotationType().getName().equals(MIXIN_MERGED)) {
                try {
                    return String.valueOf(annotation.annotationType().getMethod("mixin").invoke(annotation));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static @Nullable ConstantPools open() {
        ConstantPools known = pools;
        if (known != null) {
            return known;
        }
        Instrumentation instrumentation = JvmAccess.findCurrent();
        if (instrumentation == null) {
            return null;
        }
        synchronized (MergedMembers.class) {
            if (!asked) {
                asked = true;
                pools = ConstantPools.open(instrumentation);
            }
            return pools;
        }
    }

    public static @Nullable String findMixinIn(Class<?> type, String method, String mod) {
        Method[] methods;
        try {
            methods = type.getDeclaredMethods();
        } catch (LinkageError | RuntimeException e) {
            return null;
        }
        for (Method declared : methods) {
            String mixin = declared.getName().equals(method) ? findMixinOf(declared) : null;
            if (mixin != null && mod.equals(findModOfMixin(mixin))) {
                return mixin;
            }
        }
        return null;
    }
}
