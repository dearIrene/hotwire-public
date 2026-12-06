package dev.moon.hotwire.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jvm.ClassMemo;
import dev.moon.hotwire.redefine.ClassFacts;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

final class ReflectedOwners {
    private static final Pattern CLASS_NAME = Pattern.compile("[\\w$]+(\\.[\\w$]+)+");

    private static final byte CLASS_ENTRY = 7;
    private static final byte STRING_ENTRY = 8;

    private static final String REFLECTION = "java.lang.reflect";

    private static volatile Function<String, byte @Nullable []> bytesOf = name -> null;

    private volatile Map<String, String> modOfName = Map.of();

    private volatile Map<Class<?>, String> answers = new ConcurrentHashMap<>();

    private volatile Map<Class<?>, Set<String>> allAnswers = new ConcurrentHashMap<>();

    private static final ClassMemo<Set<String>> NAMED = new ClassMemo<>() {
        @Override
        protected Set<String> computeValue(Class<?> type) {
            return readWithOuter(type, ReflectedOwners::readNames, true);
        }
    };

    private static final ClassMemo<Set<String>> POOLED = new ClassMemo<>() {
        @Override
        protected Set<String> computeValue(Class<?> type) {
            return readWithOuter(type, ReflectedOwners::readPooled, false);
        }
    };

    private static volatile @Nullable ClassFacts kindsOf;
    private static volatile ClassFacts.@Nullable Kind<Set<String>> pooledKind;
    private static volatile ClassFacts.@Nullable Kind<Set<String>> namedKind;

    static void readBytesWith(Function<String, byte @Nullable []> bytes) {
        bytesOf = bytes;
    }

    void useNames(Map<String, String> names) {
        this.modOfName = Map.copyOf(names);
        this.answers = new ConcurrentHashMap<>();
        this.allAnswers = new ConcurrentHashMap<>();
    }

    @Nullable String findOwnerOf(Class<?> type) {
        if (this.modOfName.isEmpty() || type.isArray() || type.isPrimitive()) {
            return null;
        }

        Map<Class<?>, String> known = this.answers;
        String answer = known.get(type);
        if (answer == null) {
            answer = known.computeIfAbsent(type, this::findAfresh);
        }
        return answer.isEmpty() ? null : answer;
    }

    Set<String> findAllOwnersOf(Class<?> type) {
        if (this.modOfName.isEmpty() || type.isArray() || type.isPrimitive()) {
            return Set.of();
        }
        Map<Class<?>, Set<String>> known = this.allAnswers;
        Set<String> answer = known.get(type);
        return answer != null ? answer : known.computeIfAbsent(type, this::findAllAfresh);
    }

    private Set<String> findAllAfresh(Class<?> type) {
        if (!Wrappers.isOfAnotherMod(type) || !this.namesAnyInUse(type)) {
            return Set.of();
        }
        Set<String> mods = new HashSet<>();
        for (String name : NAMED.get(type)) {
            String mod = this.modOfName.get(name);
            if (mod != null) {
                mods.add(mod);
            }
        }
        return Set.copyOf(mods);
    }

    private String findAfresh(Class<?> type) {
        if (!Wrappers.isOfAnotherMod(type) || !this.namesAnyInUse(type)) {
            return "";
        }
        for (String name : NAMED.get(type)) {
            String mod = this.modOfName.get(name);
            if (mod != null) {
                return mod;
            }
        }
        return "";
    }

    private boolean namesAnyInUse(Class<?> type) {
        Map<String, String> inUse = this.modOfName;
        for (String name : POOLED.get(type)) {
            if (inUse.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> readWithOuter(Class<?> type, BiConsumer<byte[], Set<String>> reader, boolean code) {
        Class<?> own = type.isHidden() ? type.getNestHost() : type;
        String name = own.getName();
        Path jar = Owners.findCodeJar(own);
        Set<String> names = new HashSet<>(read(jar, name.replace('.', '/'), reader, code));
        int inner = name.indexOf('$');
        if (inner > 0 && (!code || isOuterRun(names, name))) {
            names.addAll(read(jar, name.substring(0, inner).replace('.', '/'), reader, code));
        }
        return Set.copyOf(names);
    }

    private static boolean isOuterRun(Set<String> names, String nested) {
        if (names.contains(REFLECTION)) {
            return true;
        }
        for (int at = nested.indexOf('$'); at > 0; at = nested.indexOf('$', at + 1)) {
            if (names.contains(nested.substring(0, at))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReflection(String owner, String name) {
        return owner.startsWith("java/lang/reflect/") || owner.startsWith("java/lang/invoke/")
                || (owner.equals("java/lang/Class") && (name.equals("forName") || name.equals("newInstance")
                        || name.startsWith("getMethod") || name.startsWith("getField")
                        || name.startsWith("getConstructor") || name.startsWith("getDeclared")));
    }

    private static Set<String> read(@Nullable Path jar, String internalName, BiConsumer<byte[], Set<String>> reader,
            boolean code) {
        ClassFacts.Kind<Set<String>> kind = jar == null ? null : findKind(code);
        if (jar == null || kind == null) {
            return readFrom(bytesOf.apply(internalName), reader);
        }
        Set<String> found = kind.findFiled(jar, internalName, (size, crc) -> {
            byte[] bytes = bytesOf.apply(internalName);
            return new ClassFacts.Worked<>(readFrom(bytes, reader), bytes != null && ClassFacts.isOf(bytes, size, crc));
        });
        return found == null ? Set.of() : found;
    }

    private static Set<String> readFrom(byte @Nullable [] bytes, BiConsumer<byte[], Set<String>> reader) {
        if (bytes == null) {
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        reader.accept(bytes, names);
        return Set.copyOf(names);
    }

    private static ClassFacts.@Nullable Kind<Set<String>> findKind(boolean code) {
        ClassFacts facts = Fields.findClassFacts();
        if (facts == null) {
            return null;
        }
        if (kindsOf != facts) {
            synchronized (ReflectedOwners.class) {
                if (kindsOf != facts) {
                    pooledKind = facts.kind("pooled names 1", "the classes each class file's pool names",
                            ClassFacts.Source.FILE, ReflectedOwners::isRecipe, ClassFacts.NAME_SET);
                    namedKind = facts.kind("code names 1", "the classes each class file's code names",
                            ClassFacts.Source.FILE, ReflectedOwners::isRecipe, ClassFacts.NAME_SET);
                    kindsOf = facts;
                }
            }
        }
        return code ? namedKind : pooledKind;
    }

    private static boolean isRecipe(String name) {
        return name.startsWith("dev/moon/hotwire/registration/ReflectedOwners")
                || name.startsWith("dev/moon/hotwire/classfile/GameNames")
                || name.startsWith("dev/moon/hotwire/rebuild/PreMixinReads");
    }

    private static void addName(String name, Set<String> into) {
        if (!name.startsWith("java.") && !name.startsWith("javax.") && !name.startsWith("jdk.")
                && !name.startsWith("sun.") && !GameNames.isGame(name)) {
            into.add(name.intern());
        }
    }

    private static void readPooled(byte[] bytes, Set<String> into) {
        try {
            ClassReader reader = new ClassReader(bytes);
            char[] buffer = new char[reader.getMaxStringLength()];
            for (int item = 1; item < reader.getItemCount(); item++) {
                int offset = reader.getItem(item);
                if (offset == 0) {
                    continue;
                }
                byte tag = bytes[offset - 1];
                if (tag == CLASS_ENTRY) {
                    String name = reader.readUTF8(offset, buffer);
                    if (name.charAt(0) != '[') {
                        addName(name.replace('/', '.'), into);
                    }
                } else if (tag == STRING_ENTRY) {
                    String text = reader.readUTF8(offset, buffer);
                    if (CLASS_NAME.matcher(text).matches()) {
                        addName(text, into);
                    }
                }
            }
        } catch (RuntimeException e) {
        }
    }

    private static void readNames(byte[] bytes, Set<String> into) {
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String name, String descriptor,
                                boolean isInterface) {
                            if (isReflection(owner, name)) {
                                into.add(REFLECTION);
                            } else {
                                addName(owner.replace('/', '.'), into);
                            }
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                            addName(owner.replace('/', '.'), into);
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof String text && CLASS_NAME.matcher(text).matches()) {
                                addName(text, into);
                            } else if (value instanceof Type literal && literal.getSort() == Type.OBJECT) {
                                addName(literal.getClassName(), into);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
        }
    }
}
