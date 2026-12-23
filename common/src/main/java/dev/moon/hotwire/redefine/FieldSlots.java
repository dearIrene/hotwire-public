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
import java.util.Arrays;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FieldSlots {
    private static final Logger LOGGER = LoggerFactory.getLogger(FieldSlots.class);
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

    public static boolean isSetUpByJdk(Class<?> type) {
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

        private static final @Nullable MethodHandle FIND_STATIC;

        private static final boolean STATICS_NAMED;

        private static final List<String> PROBED = List.of("first", "second");

        static {
            PlaceReader get = null;
            PlaceReader getVolatile = null;
            MethodHandle find = null;
            MethodHandle findNamed = null;
            MethodHandle findStatic = null;
            MethodHandle staticBase = null;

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
                    findStatic = lookup.unreflect(type.getMethod("staticFieldOffset", Field.class)).bindTo(unsafe);
                    staticBase = lookup.unreflect(type.getMethod("staticFieldBase", Field.class)).bindTo(unsafe);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                get = null;
                getVolatile = null;
                find = null;
                findNamed = null;
                findStatic = null;
                staticBase = null;
            }
            boolean all = get != null && getVolatile != null && find != null;
            GET = all ? get : null;
            GET_VOLATILE = all ? getVolatile : null;
            FIND = all ? find : null;
            FIND_NAMED = all ? findNamed : null;
            MethodHandle placeOfStatic = all && findStatic != null && isInClass(staticBase) ? findStatic : null;
            FIND_STATIC = placeOfStatic;
            STATICS_NAMED = placeOfStatic != null && isNamedAsByField(placeOfStatic, FIND_NAMED);
            LOGGER.info("[Hotwire] fields read by place: {}, statics {}, statics read from bytes {}", all,
                    placeOfStatic != null, STATICS_NAMED);
        }

        @SuppressWarnings("checkstyle:IllegalCatch")
        private static boolean isInClass(@Nullable MethodHandle base) {
            if (base == null) {
                return false;
            }
            try {
                for (String name : PROBED) {
                    if (base.invoke(StaticProbe.class.getDeclaredField(name)) != StaticProbe.class) {
                        return false;
                    }
                }
                return true;
            } catch (Throwable e) {
                return false;
            }
        }

        @SuppressWarnings("checkstyle:IllegalCatch")
        private static boolean isNamedAsByField(MethodHandle byField, @Nullable MethodHandle byName) {
            if (byName == null) {
                return false;
            }
            try {
                for (String name : PROBED) {
                    if ((long) byName.invoke(StaticProbe.class, name)
                            != (long) byField.invoke(StaticProbe.class.getDeclaredField(name))) {
                        return false;
                    }
                }
                return true;
            } catch (Throwable e) {
                return false;
            }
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

        @SuppressWarnings("checkstyle:IllegalCatch")
        static long findStatic(Field field) {
            MethodHandle find = FIND_STATIC;
            if (find == null) {
                return Slot.NO_PLACE;
            }
            try {
                return (long) find.invokeExact(field);
            } catch (Throwable e) {
                return Slot.NO_PLACE;
            }
        }

        static long findStatic(Class<?> owner, String name) {
            return STATICS_NAMED ? find(owner, name) : Slot.NO_PLACE;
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

    @SuppressWarnings({"unused", "FieldCanBeFinal"})
    private static final class StaticProbe {
        private int before;
        private static @Nullable Object first;
        private static long between;
        private @Nullable Object inside;
        private static volatile @Nullable Object second;
    }

    public static final class Slot {
        private static final int PLAIN_ONLY = 1 << 16;

        private static final int PLACE_NAMED = 1 << 17;

        private static final VarHandle UNHANDLED = MethodHandles.arrayElementVarHandle(Object[].class);
        private static final int UNASKED = -2;
        static final long NO_PLACE = -1;

        private volatile @Nullable Field field;

        private volatile @Nullable VarHandle handle;
        private final Class<?> owner;
        private final String name;
        private final Class<?> type;

        private final int bits;

        private volatile int place = UNASKED;

        public static Slot of(Field field) {
            return new Slot(field, false);
        }

        private Slot(Field field, boolean plainOnly) {
            this.field = field;
            this.owner = field.getDeclaringClass();
            this.name = field.getName();
            this.type = field.getType();
            this.bits = (field.getModifiers() & 0xFFFF) | (plainOnly ? PLAIN_ONLY : 0);
        }

        private Slot(Class<?> owner, String name, Class<?> type, int modifiers, @Nullable VarHandle handle,
                boolean plainOnly, boolean placeNamed) {
            this.handle = handle;
            this.owner = owner;
            this.name = name;
            this.type = type;
            this.bits = (modifiers & 0xFFFF) | (plainOnly ? PLAIN_ONLY : 0) | (placeNamed ? PLACE_NAMED : 0);
        }

        public boolean isPlainOnly() {
            return (this.bits & PLAIN_ONLY) != 0;
        }

        public String getName() {
            return this.name;
        }

        public Class<?> getType() {
            return this.type;
        }

        public int getModifiers() {
            return this.bits & 0xFFFF;
        }

        public Class<?> getDeclaringClass() {
            return this.owner;
        }

        public boolean isStatic() {
            return Modifier.isStatic(this.bits);
        }

        public @Nullable Object get(@Nullable Object holder) throws IllegalAccessException {
            boolean isStatic = this.isStatic();
            if (holder == null && isStatic && !setUp.test(this.owner)) {
                return null;
            }

            Object base = isStatic ? (holder == null ? this.owner : null) : holder;
            if (base != null) {
                int at = this.place;
                if (at == UNASKED) {
                    at = this.findPlace();
                }
                if (at >= 0 && (isStatic || this.owner.isInstance(base))) {
                    return Places.read(base, at, Modifier.isVolatile(this.bits));
                }
            }
            VarHandle read = this.findHandle();
            if (read == null) {
                Field reflected = this.field;
                if (reflected == null) {
                    throw new IllegalAccessException(this.owner.getName() + "." + this.name + " cannot be read");
                }
                return reflected.get(holder);
            }
            boolean ordered = Modifier.isVolatile(this.bits);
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
                int at = this.place == UNASKED ? this.findPlace() : this.place;
                if (at < 0) {
                    this.findHandle();
                }
            }
        }

        boolean hasHandle() {
            return this.handle != null;
        }

        public void set(@Nullable Object holder, @Nullable Object value) throws IllegalAccessException {
            if (holder == null && this.isStatic() && !setUp.test(this.owner)) {
                throw new IllegalAccessException(this.owner.getName() + "." + this.name + " is not set up");
            }

            VarHandle made = this.handle;
            VarHandle write = Modifier.isFinal(this.bits) ? null
                    : this.field != null ? (made == UNHANDLED ? null : made) : this.findHandle();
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
            boolean ordered = Modifier.isVolatile(this.bits);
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

        private int findPlace() {
            if (JvmAccess.findCurrent() == null) {
                return UNASKED;
            }
            Field reflected = this.field;
            boolean named = (this.bits & PLACE_NAMED) != 0;
            long found;
            if (this.type.isPrimitive()) {
                found = NO_PLACE;
            } else if (this.isStatic()) {
                found = reflected != null ? Places.findStatic(reflected)
                        : named ? Places.findStatic(this.owner, this.name) : NO_PLACE;
            } else {
                found = reflected != null ? Places.find(reflected)
                        : named ? Places.find(this.owner, this.name) : NO_PLACE;
            }
            int at = found >= 0 && found <= Integer.MAX_VALUE ? (int) found : (int) NO_PLACE;
            this.place = at;
            return at;
        }

        private @Nullable VarHandle findHandle() {
            VarHandle made = this.handle;
            if (made != null) {
                return made == UNHANDLED ? null : made;
            }
            Field reflected = this.field;
            try {
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(this.owner, LOOKUP);
                made = reflected != null ? lookup.unreflectVarHandle(reflected) : this.isStatic()
                        ? lookup.findStaticVarHandle(this.owner, this.name, this.type)
                        : lookup.findVarHandle(this.owner, this.name, this.type);
                this.handle = made;
                return made;
            } catch (ReflectiveOperationException | RuntimeException e) {
                this.handle = UNHANDLED;
                return null;
            }
        }

        public Field asField() throws NoSuchFieldException {
            Field made = this.field;
            if (made == null) {
                made = findDeclared(this.owner, this.name, this.type);
                made.setAccessible(true);
                this.field = made;
            }
            return made;
        }

        private static Field findDeclared(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
            for (Field one : owner.getDeclaredFields()) {
                if (one.getName().equals(name) && one.getType() == type) {
                    return one;
                }
            }
            throw new NoSuchFieldException(owner.getName() + "." + name);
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

    private static final Read NOTHING = new Read(List.of(), Set.of());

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
                slots.add(new Slot(type, field.name(), fieldType, field.access(), handle, field.plainOnly(), false));
            } catch (ReflectiveOperationException | SecurityException e) {
            }
        }
        return new Read(slots, unloaded);
    }

    public static Read readFields(Class<?> type, List<ClassHeader.Member> fields,
            Function<String, @Nullable Class<?>> typeOf) {
        return readFields(type, fields, fields, typeOf);
    }

    public static Read readFields(Class<?> type, List<ClassHeader.Member> fields, List<ClassHeader.Member> declared,
            Function<String, @Nullable Class<?>> typeOf) {
        if (fields.isEmpty()) {
            return NOTHING;
        }
        boolean shared = isAnyNameShared(declared);
        boolean open = isOpen(type);
        List<Slot> slots = new ArrayList<>(fields.size());
        Set<String> unloaded = null;
        for (ClassHeader.Member field : fields) {
            Class<?> fieldType = findLoadedType(field.desc(), typeOf);
            if (fieldType == null) {
                if (unloaded == null) {
                    unloaded = new LinkedHashSet<>();
                }
                unloaded.add(Objects.requireNonNull(findClassName(field.desc())));
                continue;
            }

            if (open) {
                slots.add(new Slot(type, field.name(), fieldType, field.access(), null, field.plainOnly(),
                        !shared || isNamedOnce(declared, field.name())));
            }
        }
        return new Read(slots, unloaded == null ? Set.of() : unloaded);
    }

    private static boolean isOpen(Class<?> type) {
        Module module = type.getModule();
        Module own = FieldSlots.class.getModule();
        return own.canRead(module) && (!module.isNamed() || module.isOpen(type.getPackageName(), own));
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

    private static boolean isAnyNameShared(List<ClassHeader.Member> fields) {
        int count = fields.size();
        if (count > 32) {
            String[] names = new String[count];
            for (int at = 0; at < count; at++) {
                names[at] = fields.get(at).name();
            }
            Arrays.sort(names);
            for (int at = 1; at < count; at++) {
                if (names[at].equals(names[at - 1])) {
                    return true;
                }
            }
            return false;
        }
        for (int at = 1; at < count; at++) {
            String name = fields.get(at).name();
            for (int before = 0; before < at; before++) {
                if (fields.get(before).name().equals(name)) {
                    return true;
                }
            }
        }
        return false;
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
