package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.FieldTable;
import dev.moon.hotwire.jvm.JvmAccess;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

public final class FieldSlots {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private FieldSlots() {
    }

    private static volatile Predicate<Class<?>> setUp = FieldSlots::isSetUpByJdk;
    public static void readStaticsWhen(Predicate<Class<?>> isSetUp) {
        setUp = isSetUp;
    }

    public static boolean isSetUp(Class<?> type) {
        return setUp.test(type);
    }

    private static final class SetUpCheck {
        private static final @Nullable MethodHandle SHOULD_INITIALIZE = find();

        private SetUpCheck() {
        }

        private static @Nullable MethodHandle find() {
            Instrumentation open = JvmAccess.findCurrent();
            if (open == null) {
                return null;
            }
            try {
                open.redefineModule(Object.class.getModule(), Set.of(), Map.of("jdk.internal.misc",
                        Set.of(FieldSlots.class.getModule())), Map.of(), Set.of(), Map.of());
                Class<?> type = Class.forName("jdk.internal.misc.Unsafe");
                Object unsafe = type.getMethod("getUnsafe").invoke(null);
                return MethodHandles.lookup().unreflect(type.getMethod("shouldBeInitialized", Class.class))
                        .bindTo(unsafe);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return null;
            }
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static boolean isSetUpByJdk(Class<?> type) {
        MethodHandle check = SetUpCheck.SHOULD_INITIALIZE;
        if (check == null) {
            return true;
        }
        try {
            return !(boolean) check.invokeExact(type);
        } catch (RuntimeException e) {
            return true;
        } catch (Error e) {
            throw e;
        } catch (Throwable e) {
            return true;
        }
    }

    public static final String NOT_SET_UP = "<not set up>";

    static boolean readsByPlace() {
        return Places.GET != null;
    }

    private static final class Places {
        private static final @Nullable PlaceReader GET;
        private static final @Nullable PlaceReader GET_VOLATILE;
        private static final @Nullable MethodHandle FIND;

        private static final @Nullable MethodHandle FIND_NAMED;

        static {
            PlaceReader get = null;
            PlaceReader getVolatile = null;
            MethodHandle find = null;
            MethodHandle findNamed = null;

            Instrumentation open = JvmAccess.findCurrent();
            try {
                if (open != null) {
                    open.redefineModule(Object.class.getModule(), Set.of(), Map.of("jdk.internal.misc",
                            Set.of(FieldSlots.class.getModule())), Map.of(), Set.of(), Map.of());
                    Class<?> type = Class.forName("jdk.internal.misc.Unsafe");
                    Object unsafe = type.getMethod("getUnsafe").invoke(null);
                    MethodHandles.Lookup lookup = MethodHandles.lookup();
                    get = makeReader(lookup, type, unsafe, "getReference");
                    getVolatile = makeReader(lookup, type, unsafe, "getReferenceVolatile");
                    find = lookup.unreflect(type.getMethod("objectFieldOffset", Field.class)).bindTo(unsafe);
                    findNamed = lookup.unreflect(type.getMethod("objectFieldOffset", Class.class, String.class))
                            .bindTo(unsafe);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                get = null;
                getVolatile = null;
                find = null;
                findNamed = null;
            }
            boolean all = get != null && getVolatile != null && find != null;
            GET = all ? get : null;
            GET_VOLATILE = all ? getVolatile : null;
            FIND = all ? find : null;
            FIND_NAMED = all ? findNamed : null;
        }

        private Places() {
        }

        @SuppressWarnings("checkstyle:IllegalCatch")
        private static @Nullable PlaceReader makeReader(MethodHandles.Lookup lookup, Class<?> type, Object unsafe,
                String name) {
            MethodType read = MethodType.methodType(Object.class, Object.class, long.class);
            try {
                CallSite site = LambdaMetafactory.metafactory(lookup, "read", MethodType.methodType(PlaceReader.class,
                        type), read, lookup.findVirtual(type, name, read), read);
                return (PlaceReader) site.getTarget().invoke(unsafe);
            } catch (Throwable e) {
                return null;
            }
        }

        @SuppressWarnings("checkstyle:IllegalCatch")
        static long find(Field field) {
            MethodHandle find = FIND;
            if (find == null) {
                return Slot.NO_PLACE;
            }
            try {
                return (long) find.invokeExact(field);
            } catch (Throwable e) {
                return Slot.NO_PLACE;
            }
        }

        @SuppressWarnings("checkstyle:IllegalCatch")
        static long find(Class<?> owner, String name) {
            MethodHandle find = FIND_NAMED;
            if (find == null) {
                return Slot.NO_PLACE;
            }
            try {
                return (long) find.invokeExact(owner, name);
            } catch (Throwable e) {
                return Slot.NO_PLACE;
            }
        }

        static @Nullable Object read(Object holder, long place, boolean ordered) throws IllegalAccessException {
            PlaceReader reader = ordered ? GET_VOLATILE : GET;
            if (reader == null) {
                throw new IllegalAccessException("no reads by place");
            }
            return reader.read(holder, place);
        }
    }

    private interface PlaceReader {
        @Nullable Object read(Object holder, long place);
    }

    public static final class Slot {
        private volatile @Nullable Field field;
        private volatile @Nullable VarHandle handle;

        private final MethodHandles.@Nullable Lookup lookup;

        private volatile boolean unhandled;
        private final Class<?> owner;
        private final String name;
        private final Class<?> type;
        private final int modifiers;

        private final boolean plainOnly;

        private final boolean placeNamed;

        private volatile long place = UNASKED;
        private static final long UNASKED = -2;
        static final long NO_PLACE = -1;

        public static Slot of(Field field) {
            return new Slot(field, false);
        }

        private Slot(Field field, boolean plainOnly) {
            this.field = field;
            this.owner = field.getDeclaringClass();
            this.name = field.getName();
            this.type = field.getType();
            this.modifiers = field.getModifiers();
            this.lookup = null;
            this.plainOnly = plainOnly;
            this.placeNamed = false;
        }

        private Slot(Class<?> owner, String name, Class<?> type, int modifiers, @Nullable VarHandle handle,
                MethodHandles.@Nullable Lookup lookup, boolean plainOnly, boolean placeNamed) {
            this.handle = handle;
            this.lookup = lookup;
            this.owner = owner;
            this.name = name;
            this.type = type;
            this.modifiers = modifiers;
            this.plainOnly = plainOnly;
            this.placeNamed = placeNamed;
        }

        public boolean isPlainOnly() {
            return this.plainOnly;
        }

        public String getName() {
            return this.name;
        }

        public Class<?> getType() {
            return this.type;
        }

        public int getModifiers() {
            return this.modifiers;
        }

        public Class<?> getDeclaringClass() {
            return this.owner;
        }

        public boolean isStatic() {
            return Modifier.isStatic(this.modifiers);
        }

        public @Nullable Object get(@Nullable Object holder) throws IllegalAccessException {
            if (holder != null) {
                long at = this.place;
                if (at == UNASKED) {
                    at = this.findPlace();
                }

                if (at >= 0 && this.owner.isInstance(holder)) {
                    return Places.read(holder, at, Modifier.isVolatile(this.modifiers));
                }
            }
            if (holder == null && this.isStatic() && !setUp.test(this.owner)) {
                return null;
            }
            VarHandle read = this.findHandle();
            if (read == null) {
                Field reflected = this.field;
                if (reflected == null) {
                    throw new IllegalAccessException(this.owner.getName() + "." + this.name + " cannot be read");
                }
                return reflected.get(holder);
            }
            boolean ordered = Modifier.isVolatile(this.modifiers);
            try {
                if (this.isStatic()) {
                    return ordered ? (Object) read.getVolatile() : (Object) read.get();
                }
                return ordered ? (Object) read.getVolatile(holder) : (Object) read.get(holder);
            } catch (RuntimeException | LinkageError e) {
                throw new IllegalAccessException(this.owner.getName() + "." + this.name + ": " + e);
            }
        }

        public void prepareHandle() {
            if (this.isStatic() && setUp.test(this.owner)) {
                this.findHandle();
            }
        }

        public void set(@Nullable Object holder, @Nullable Object value) throws IllegalAccessException {
            if (holder == null && this.isStatic() && !setUp.test(this.owner)) {
                throw new IllegalAccessException(this.owner.getName() + "." + this.name + " is not set up");
            }

            VarHandle write = Modifier.isFinal(this.modifiers) ? null
                    : this.field != null ? this.handle : this.findHandle();
            if (write == null) {
                Field reflected;
                try {
                    reflected = this.asField();
                } catch (NoSuchFieldException | RuntimeException e) {
                    throw new IllegalAccessException(this.owner.getName() + "." + this.name + " cannot be set: " + e);
                }
                reflected.set(holder, value);
                return;
            }
            boolean ordered = Modifier.isVolatile(this.modifiers);
            try {
                if (this.isStatic() && ordered) {
                    write.setVolatile(value);
                } else if (this.isStatic()) {
                    write.set(value);
                } else if (ordered) {
                    write.setVolatile(holder, value);
                } else {
                    write.set(holder, value);
                }
            } catch (RuntimeException | LinkageError e) {
                throw new IllegalAccessException(this.owner.getName() + "." + this.name + ": " + e);
            }
        }

        private long findPlace() {
            if (JvmAccess.findCurrent() == null) {
                return UNASKED;
            }
            Field reflected = this.field;
            long at = this.isStatic() || this.type.isPrimitive() ? NO_PLACE : reflected != null
                    ? Places.find(reflected) : this.placeNamed ? Places.find(this.owner, this.name) : NO_PLACE;
            this.place = at;
            return at;
        }

        private @Nullable VarHandle findHandle() {
            VarHandle made = this.handle;
            Field reflected = this.field;
            MethodHandles.Lookup found = this.lookup;
            if (made != null || this.unhandled || (reflected == null && found == null)) {
                return made;
            }
            try {
                made = reflected != null
                        ? MethodHandles.privateLookupIn(this.owner, LOOKUP).unreflectVarHandle(reflected)
                        : this.isStatic() ? Objects.requireNonNull(found).findStaticVarHandle(this.owner, this.name,
                                this.type) : Objects.requireNonNull(found).findVarHandle(this.owner, this.name,
                                this.type);
                this.handle = made;
            } catch (ReflectiveOperationException | RuntimeException e) {
                this.unhandled = true;
            }
            return made;
        }

        public Field asField() throws NoSuchFieldException {
            Field made = this.field;
            if (made == null) {
                made = this.owner.getDeclaredField(this.name);
                made.setAccessible(true);
                this.field = made;
            }
            return made;
        }

        @Override
        public String toString() {
            return this.owner.getName() + "." + this.name;
        }
    }

    public record Read(List<Slot> slots, Set<String> unloaded) {
        public Read {
            slots = List.copyOf(slots);
            unloaded = Set.copyOf(unloaded);
        }
    }

    public static Read read(Class<?> type, byte @Nullable [] bytes, Predicate<String> loaded) {
        if (!isSetUp(type)) {
            if (bytes == null) {
                return new Read(List.of(), Set.of(NOT_SET_UP));
            }
            ClassLoader loader = type.getClassLoader();
            Read made = readFields(type, FieldTable.findFields(bytes), binary -> isLoaded(binary, loaded)
                    ? findType("L" + binary.replace('.', '/') + ";", loader) : null);
            Set<String> left = new LinkedHashSet<>(made.unloaded());
            left.add(NOT_SET_UP);
            return new Read(made.slots(), left);
        }
        if (bytes == null) {
            return new Read(readByReflection(type, Set.of()), Set.of());
        }
        List<ClassHeader.Member> declared = FieldTable.findFields(bytes);
        Set<String> plain = new HashSet<>();
        for (ClassHeader.Member field : declared) {
            if (field.plainOnly()) {
                plain.add(field.name());
            }
        }
        Set<String> unloaded = new LinkedHashSet<>();
        for (ClassHeader.Member field : declared) {
            String binary = findClassName(field.desc());
            if (binary != null && !isLoaded(binary, loaded)) {
                unloaded.add(binary);
            }
        }
        if (unloaded.isEmpty()) {
            return new Read(readByReflection(type, plain), Set.of());
        }
        List<Slot> slots = new ArrayList<>();
        MethodHandles.Lookup lookup;
        try {
            lookup = MethodHandles.privateLookupIn(type, LOOKUP);
        } catch (IllegalAccessException | SecurityException e) {
            return new Read(slots, unloaded);
        }
        for (ClassHeader.Member field : declared) {
            String binary = findClassName(field.desc());
            if (binary != null && unloaded.contains(binary)) {
                continue;
            }
            Class<?> fieldType = findType(field.desc(), type.getClassLoader());
            if (fieldType == null) {
                continue;
            }
            boolean isStatic = (field.access() & Opcodes.ACC_STATIC) != 0;
            try {
                if (isStatic) {
                    lookup.findStaticGetter(type, field.name(), fieldType);
                }
                VarHandle handle = isStatic ? null : lookup.findVarHandle(type, field.name(), fieldType);
                slots.add(new Slot(type, field.name(), fieldType, field.access(), handle, isStatic ? lookup : null,
                        field.plainOnly(), false));
            } catch (ReflectiveOperationException | SecurityException e) {
            }
        }
        return new Read(slots, unloaded);
    }

    public static Read readFields(Class<?> type, List<ClassHeader.Member> fields,
            Function<String, @Nullable Class<?>> typeOf) {
        List<Slot> slots = new ArrayList<>();
        Set<String> unloaded = new LinkedHashSet<>();
        MethodHandles.Lookup lookup = null;
        for (ClassHeader.Member field : fields) {
            Class<?> fieldType = findLoadedType(field.desc(), typeOf);
            if (fieldType == null) {
                unloaded.add(Objects.requireNonNull(findClassName(field.desc())));
                continue;
            }
            try {
                if (lookup == null) {
                    lookup = MethodHandles.privateLookupIn(type, LOOKUP);
                }

                slots.add(new Slot(type, field.name(), fieldType, field.access(), null, lookup, field.plainOnly(),
                        (field.access() & Opcodes.ACC_STATIC) == 0 && isNamedOnce(fields, field.name())));
            } catch (ReflectiveOperationException | SecurityException e) {
            }
        }
        return new Read(slots, unloaded);
    }

    private static @Nullable Class<?> findLoadedType(String descriptor, Function<String, @Nullable Class<?>> typeOf) {
        int dimensions = 0;
        while (descriptor.charAt(dimensions) == '[') {
            dimensions++;
        }
        Class<?> found = switch (descriptor.charAt(dimensions)) {
            case 'Z' -> boolean.class;
            case 'B' -> byte.class;
            case 'C' -> char.class;
            case 'S' -> short.class;
            case 'I' -> int.class;
            case 'J' -> long.class;
            case 'F' -> float.class;
            case 'D' -> double.class;
            default -> typeOf.apply(descriptor.substring(dimensions + 1, descriptor.length() - 1).replace('/', '.'));
        };
        for (int at = 0; found != null && at < dimensions; at++) {
            found = found.arrayType();
        }
        return found;
    }

    private static List<Slot> readByReflection(Class<?> type, Set<String> plain) {
        List<Slot> out = new ArrayList<>();
        try {
            for (Field field : type.getDeclaredFields()) {
                try {
                    field.setAccessible(true);
                    out.add(new Slot(field, plain.contains(field.getName())));
                } catch (InaccessibleObjectException | SecurityException e) {
                }
            }
        } catch (LinkageError e) {
        }
        return out;
    }

    private static boolean isNamedOnce(List<ClassHeader.Member> fields, String name) {
        int named = 0;
        for (ClassHeader.Member field : fields) {
            if (field.name().equals(name) && ++named > 1) {
                return false;
            }
        }
        return true;
    }

    static @Nullable String findClassName(String descriptor) {
        Type type = Type.getType(descriptor);
        if (type.getSort() == Type.ARRAY) {
            type = type.getElementType();
        }
        return type.getSort() == Type.OBJECT ? type.getClassName() : null;
    }

    static boolean isLoaded(String binary, Predicate<String> loaded) {
        return binary.startsWith("java.") || binary.startsWith("javax.") || binary.startsWith("jdk.")
                || binary.startsWith("sun.") || loaded.test(binary);
    }

    private static @Nullable Class<?> findType(String descriptor, @Nullable ClassLoader loader) {
        Type type = Type.getType(descriptor);
        try {
            return switch (type.getSort()) {
                case Type.BOOLEAN -> boolean.class;
                case Type.BYTE -> byte.class;
                case Type.CHAR -> char.class;
                case Type.SHORT -> short.class;
                case Type.INT -> int.class;
                case Type.LONG -> long.class;
                case Type.FLOAT -> float.class;
                case Type.DOUBLE -> double.class;
                case Type.ARRAY -> Class.forName(type.getDescriptor().replace('/', '.'), false, loader);
                default -> Class.forName(type.getClassName(), false, loader);
            };
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }
}
