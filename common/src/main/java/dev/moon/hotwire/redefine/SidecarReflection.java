package dev.moon.hotwire.redefine;

import dev.moon.hotwire.jvm.ClassMemo;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SidecarReflection {
    private static final String OWN_MARK = "hotwire$";
    private static final StackWalker FRAMES = StackWalker.getInstance();
    private static final Logger LOGGER = LoggerFactory.getLogger(SidecarReflection.class);

    private static final Set<Object> TOLD = ConcurrentHashMap.newKeySet();

    private SidecarReflection() {
    }

    private static void refuseIfOff(Class<?> type, String name) throws NoSuchMethodException {
        if (Tripwire.isOfHiddenMod(type)) {
            throw new NoSuchMethodException(name + ": its mod is off");
        }
    }

    public static Class<?> forName(String name, Class<?> caller) throws ClassNotFoundException {
        return forName(name, true, caller.getClassLoader(), caller);
    }

    public static Class<?> forName(String name, boolean initialize, @Nullable ClassLoader loader, Class<?> caller)
            throws ClassNotFoundException {
        if (!Tripwire.isAnyOff() && !ArrivingClasses.isAny()) {
            return Class.forName(name, initialize, loader);
        }

        if (!ArrivingClasses.isIn() && ArrivingClasses.isArriving(name)
                && !ArrivingClasses.isArriving(caller.getName())
                && !ArrivingClasses.isStarting() && !isArrivingBelow()) {
            throw new ClassNotFoundException(name);
        }
        if (!Tripwire.isAnyOff()) {
            return Class.forName(name, initialize, loader);
        }
        Class<?> found = Class.forName(name, false, loader);
        if (Tripwire.isOfHiddenMod(found)
                && !Objects.equals(Tripwire.findOwner(found), Tripwire.findOwner(caller))) {
            throw new ClassNotFoundException(name);
        }
        return initialize ? Class.forName(name, true, loader) : found;
    }

    private static boolean isArrivingBelow() {
        return FRAMES.walk(frames -> frames.anyMatch(frame -> ArrivingClasses.isArriving(frame.getClassName())));
    }

    public static Method getDeclaredMethod(Class<?> type, String name, Class<?>... params)
            throws NoSuchMethodException {
        refuseIfOff(type, name);
        try {
            return type.getDeclaredMethod(name, params);
        } catch (NoSuchMethodException absent) {
            Method added = findAddedMethod(type, name, params);
            if (added == null) {
                throw absent;
            }
            return added;
        }
    }

    public static Method getMethod(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        refuseIfOff(type, name);
        try {
            return type.getMethod(name, params);
        } catch (NoSuchMethodException absent) {
            for (Class<?> at = type; at != null; at = at.getSuperclass()) {
                Method added = findAddedMethod(at, name, params);
                if (added != null) {
                    return added;
                }
            }
            throw absent;
        }
    }

    public static MethodHandle findVirtual(MethodHandles.Lookup lookup, Class<?> type, String name, MethodType shape)
            throws NoSuchMethodException, IllegalAccessException {
        try {
            MethodHandle found = lookup.findVirtual(type, name, shape);
            return isDuck(type) && declares(type, name, shape.parameterArray()) ? makeDuckHandle(type, name, shape)
                    : found;
        } catch (NoSuchMethodException absent) {
            return findAddedHandle(lookup, type, name, shape, false, absent);
        }
    }

    private static boolean isDuck(Class<?> type) {
        return Linker.isDucked() && type.isInterface() && Linker.getDucks().contains(INTERNAL.get(type));
    }

    private static boolean declares(Class<?> face, String name, Class<?>... params) {
        try {
            return !Modifier.isStatic(face.getMethod(name, params).getModifiers());
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }

    private static MethodHandle makeDuckHandle(Class<?> duck, String name, MethodType shape) {
        return Linker.bootstrapDuck(MethodHandles.lookup(), name, shape.insertParameterTypes(0, Object.class),
                INTERNAL.get(duck), name, shape.toMethodDescriptorString()).dynamicInvoker();
    }

    public static MethodHandle findStatic(MethodHandles.Lookup lookup, Class<?> type, String name, MethodType shape)
            throws NoSuchMethodException, IllegalAccessException {
        try {
            return lookup.findStatic(type, name, shape);
        } catch (NoSuchMethodException absent) {
            return findAddedHandle(lookup, type, name, shape, true, absent);
        }
    }

    private static MethodHandle findAddedHandle(MethodHandles.Lookup lookup, Class<?> type, String name,
            MethodType shape, boolean isStatic, NoSuchMethodException absent) throws NoSuchMethodException {
        String descriptor = shape.toMethodDescriptorString();
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            Method added = findAddedMethod(at, name, shape.parameterArray());
            if (added != null && Linker.standsForInstanceMethod(added.getDeclaringClass(), name
                    + MethodType.methodType(added.getReturnType(), added.getParameterTypes()).descriptorString())
                    != isStatic) {
                try {
                    return Linker.bootstrapMoved(lookup, name, isStatic ? shape : shape.insertParameterTypes(0, type),
                            at.getName(), name, descriptor, isStatic ? 1 : 0).dynamicInvoker();
                } catch (ReflectiveOperationException e) {
                    absent.addSuppressed(e);
                }
            }
        }
        throw absent;
    }

    public static Method[] getDeclaredMethods(Class<?> type) {
        List<Method> all = new ArrayList<>(Arrays.asList(type.getDeclaredMethods()));
        all.removeIf(SidecarReflection::isHotwires);
        all.addAll(findAddedMethods(type));
        return all.toArray(Method[]::new);
    }

    public static Method[] getMethods(Class<?> type) {
        List<Method> all = new ArrayList<>(Arrays.asList(type.getMethods()));
        all.removeIf(SidecarReflection::isHotwires);
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            all.addAll(findAddedMethods(at));
        }
        return all.toArray(Method[]::new);
    }

    static boolean isHotwires(Method method) {
        return method.getName().contains(OWN_MARK) || method.getName().contains(OverwriteSites.MARK);
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    public static @Nullable Object invoke(Method method, @Nullable Object receiver, Object @Nullable ... args)
            throws IllegalAccessException, InvocationTargetException {
        Object[] given = args == null ? new Object[0] : args;
        Class<?> owner = method.getDeclaringClass();
        if (owner.isHidden() && Linker.standsForInstanceMethod(owner, method.getName() + MethodType.methodType(
                method.getReturnType(), method.getParameterTypes()).descriptorString())) {
            List<@Nullable Object> all = putFirst(receiver, given);
            if (receiver != null) {
                Class<?>[] taken = method.getParameterTypes();
                MethodType shape = MethodType.methodType(method.getReturnType(),
                        Arrays.copyOfRange(taken, 1, taken.length));
                MethodHandle found;
                try {
                    found = Linker.findMoved(method.getName(), shape.toMethodDescriptorString(), receiver.getClass(),
                            null);
                } catch (Throwable absent) {
                    return method.invoke(null, all.toArray());
                }
                return run(found, all);
            }
            return method.invoke(null, all.toArray());
        }
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        if (receiver == null && !isStatic && TOLD.add(method)) {
            LOGGER.info("[Hotwire] {} of {} is no static method, and was called with no object", method.getName(),
                    method.getDeclaringClass().getName());
        }
        if (receiver != null && !isStatic && !owner.isInstance(receiver) && isInstance(owner, receiver)) {
            return run(makeDuckHandle(owner, method.getName(), MethodType.methodType(method.getReturnType(),
                    method.getParameterTypes())), putFirst(receiver, given));
        }
        try {
            return method.invoke(receiver, given);
        } catch (IllegalAccessException refused) {
            return run(openAsCaller(refused, lookup -> lookup.unreflect(method)),
                    isStatic ? Arrays.asList(given) : putFirst(receiver, given));
        }
    }

    private static List<@Nullable Object> putFirst(@Nullable Object receiver, @Nullable Object[] given) {
        List<@Nullable Object> all = new ArrayList<>();
        all.add(receiver);
        all.addAll(Arrays.asList(given));
        return all;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static @Nullable Object run(MethodHandle handle, List<@Nullable Object> all)
            throws InvocationTargetException {
        try {
            return handle.invokeWithArguments(all);
        } catch (Throwable thrown) {
            throw new InvocationTargetException(thrown);
        }
    }

    public static Field getDeclaredField(Class<?> type, String name) throws NoSuchFieldException {
        if (Tripwire.isOfHiddenMod(type)) {
            throw new NoSuchFieldException(name + ": its mod is off");
        }
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException absent) {
            Field added = findAddedField(type, name);
            if (added == null) {
                NoSuchFieldException named = new NoSuchFieldException(type.getName() + "#" + name
                        + (FieldHolders.findHolderClassOf(type) == null ? " with no added fields"
                                : " nor in its added fields"));
                named.setStackTrace(absent.getStackTrace());
                throw named;
            }
            return added;
        }
    }

    public static Field getField(Class<?> type, String name) throws NoSuchFieldException {
        if (Tripwire.isOfHiddenMod(type)) {
            throw new NoSuchFieldException(name + ": its mod is off");
        }
        try {
            return type.getField(name);
        } catch (NoSuchFieldException absent) {
            for (Class<?> at = type; at != null; at = at.getSuperclass()) {
                Field added = findAddedField(at, name);
                if (added != null) {
                    return added;
                }
            }
            throw absent;
        }
    }

    public static Field[] getDeclaredFields(Class<?> type) {
        List<Field> all = new ArrayList<>(Arrays.asList(type.getDeclaredFields()));
        Class<?> holder = FieldHolders.findHolderClassOf(type);
        if (holder != null) {
            all.addAll(Arrays.asList(holder.getDeclaredFields()));
            tellMovedFieldsRead(type, holder);
        }
        return all.toArray(Field[]::new);
    }

    public static Field[] getFields(Class<?> type) {
        List<Field> all = new ArrayList<>(Arrays.asList(type.getFields()));
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            Class<?> holder = FieldHolders.findHolderClassOf(at);
            if (holder != null) {
                all.addAll(Arrays.asList(holder.getDeclaredFields()));
                tellMovedFieldsRead(at, holder);
            }
        }
        return all.toArray(Field[]::new);
    }

    private static void tellMovedFieldsRead(Class<?> type, Class<?> holder) {
        if (TOLD.add(type.getName())) {
            LOGGER.info("[Hotwire] {} was read for its fields, {} of them moved out by a switch", type.getName(),
                    holder.getDeclaredFields().length);
        }
    }

    public static @Nullable Object get(Field field, @Nullable Object receiver) throws IllegalAccessException {
        Field current = FieldHolders.getCurrent(field);
        Object target = findTarget(field, receiver);
        try {
            return current.get(target);
        } catch (IllegalAccessException refused) {
            MethodHandle getter = openAsCaller(refused, lookup -> lookup.unreflectGetter(current));
            return runOpened(Modifier.isStatic(current.getModifiers()) ? List.of() : Arrays.asList(target), getter);
        }
    }

    public static void set(Field field, @Nullable Object receiver, @Nullable Object value)
            throws IllegalAccessException {
        Field current = FieldHolders.getCurrent(field);
        Object target = findTarget(field, receiver);
        try {
            current.set(target, value);
        } catch (IllegalAccessException refused) {
            int modifiers = current.getModifiers();
            if (Modifier.isFinal(modifiers) && !Modifier.isStatic(modifiers) && current.trySetAccessible()) {
                current.set(target, value);
                return;
            }
            MethodHandle setter = openAsCaller(refused, lookup -> lookup.unreflectSetter(current));
            runOpened(Modifier.isStatic(current.getModifiers()) ? Arrays.asList(value) : Arrays.asList(target, value),
                    setter);
        }
    }

    public static int getInt(Field field, @Nullable Object receiver) throws IllegalAccessException {
        try {
            return FieldHolders.getCurrent(field).getInt(findTarget(field, receiver));
        } catch (IllegalAccessException refused) {
            return ((Number) Objects.requireNonNull(get(field, receiver))).intValue();
        }
    }

    public static long getLong(Field field, @Nullable Object receiver) throws IllegalAccessException {
        try {
            return FieldHolders.getCurrent(field).getLong(findTarget(field, receiver));
        } catch (IllegalAccessException refused) {
            return ((Number) Objects.requireNonNull(get(field, receiver))).longValue();
        }
    }

    public static boolean getBoolean(Field field, @Nullable Object receiver) throws IllegalAccessException {
        try {
            return FieldHolders.getCurrent(field).getBoolean(findTarget(field, receiver));
        } catch (IllegalAccessException refused) {
            return (Boolean) Objects.requireNonNull(get(field, receiver));
        }
    }

    public static double getDouble(Field field, @Nullable Object receiver) throws IllegalAccessException {
        try {
            return FieldHolders.getCurrent(field).getDouble(findTarget(field, receiver));
        } catch (IllegalAccessException refused) {
            return ((Number) Objects.requireNonNull(get(field, receiver))).doubleValue();
        }
    }

    public static float getFloat(Field field, @Nullable Object receiver) throws IllegalAccessException {
        try {
            return FieldHolders.getCurrent(field).getFloat(findTarget(field, receiver));
        } catch (IllegalAccessException refused) {
            return ((Number) Objects.requireNonNull(get(field, receiver))).floatValue();
        }
    }

    public static void setInt(Field field, @Nullable Object receiver, int value) throws IllegalAccessException {
        try {
            FieldHolders.getCurrent(field).setInt(findTarget(field, receiver), value);
        } catch (IllegalAccessException refused) {
            set(field, receiver, value);
        }
    }

    public static void setLong(Field field, @Nullable Object receiver, long value) throws IllegalAccessException {
        try {
            FieldHolders.getCurrent(field).setLong(findTarget(field, receiver), value);
        } catch (IllegalAccessException refused) {
            set(field, receiver, value);
        }
    }

    public static void setBoolean(Field field, @Nullable Object receiver, boolean value)
            throws IllegalAccessException {
        try {
            FieldHolders.getCurrent(field).setBoolean(findTarget(field, receiver), value);
        } catch (IllegalAccessException refused) {
            set(field, receiver, value);
        }
    }

    public static void setDouble(Field field, @Nullable Object receiver, double value) throws IllegalAccessException {
        try {
            FieldHolders.getCurrent(field).setDouble(findTarget(field, receiver), value);
        } catch (IllegalAccessException refused) {
            set(field, receiver, value);
        }
    }

    public static void setFloat(Field field, @Nullable Object receiver, float value) throws IllegalAccessException {
        try {
            FieldHolders.getCurrent(field).setFloat(findTarget(field, receiver), value);
        } catch (IllegalAccessException refused) {
            set(field, receiver, value);
        }
    }

    private static final ClassMemo<String> INTERNAL = new ClassMemo<>() {
        @Override
        protected String computeValue(Class<?> type) {
            return Type.getInternalName(type);
        }
    };

    public static boolean isInstance(Class<?> type, @Nullable Object object) {
        return type.isInstance(object) || (Linker.isDucked() && Linker.carries(INTERNAL.get(type), object));
    }

    public static @Nullable Object cast(Class<?> type, @Nullable Object object) {
        if (object == null || isInstance(type, object)) {
            return object;
        }
        throw new ClassCastException("Cannot cast " + object.getClass().getName() + " to " + type.getName());
    }

    public static boolean isAssignableFrom(Class<?> type, Class<?> other) {
        return type.isAssignableFrom(other) || (Linker.isDucked() && DuckCalls.carries(INTERNAL.get(type), other));
    }

    private interface Unreflect {
        MethodHandle open(MethodHandles.Lookup lookup) throws IllegalAccessException;
    }

    private static MethodHandle openAsCaller(IllegalAccessException refused, Unreflect unreflect)
            throws IllegalAccessException {
        Class<?> caller = StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE,
                StackWalker.Option.SHOW_HIDDEN_FRAMES)).walk(frames -> frames
                .map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type != SidecarReflection.class && type.getClassLoader() != null).findFirst()
                .orElse(null));
        if (caller == null) {
            throw refused;
        }
        try {
            return unreflect.open(MethodHandles.privateLookupIn(caller, MethodHandles.lookup()));
        } catch (IllegalAccessException notAllowed) {
            if (!caller.isHidden()) {
                throw refused;
            }
        }
        try {
            return unreflect.open(MethodHandles.privateLookupIn(caller.getNestHost(), MethodHandles.lookup()));
        } catch (IllegalAccessException notAllowed) {
            Class<?> shown = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                    .map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(type -> type != SidecarReflection.class).findFirst().orElse(null));
            if (shown == null) {
                throw refused;
            }
            try {
                return unreflect.open(MethodHandles.privateLookupIn(shown, MethodHandles.lookup()));
            } catch (IllegalAccessException stillNot) {
                throw refused;
            }
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static @Nullable Object runOpened(List<@Nullable Object> args, MethodHandle handle) {
        try {
            return handle.invokeWithArguments(args);
        } catch (RuntimeException | Error thrown) {
            throw thrown;
        } catch (Throwable thrown) {
            throw new IllegalStateException(thrown);
        }
    }

    private static @Nullable Object findTarget(Field field, @Nullable Object receiver) {
        if (receiver == null || Modifier.isStatic(field.getModifiers())
                || !FieldHolders.isHolderClass(field.getDeclaringClass())) {
            return receiver;
        }
        return FieldHolders.getHolderOf(field.getDeclaringClass(), receiver);
    }

    private static @Nullable Method findAddedMethod(Class<?> type, String name, Class<?>[] params) {
        MethodHandles.Lookup side = Linker.findCurrentLookup(type);
        if (side == null) {
            return null;
        }
        Class<?>[] withSelf = new Class<?>[params.length + 1];
        withSelf[0] = type;
        System.arraycopy(params, 0, withSelf, 1, params.length);
        try {
            return side.lookupClass().getDeclaredMethod(name, withSelf);
        } catch (NoSuchMethodException instanceAbsent) {
            try {
                return side.lookupClass().getDeclaredMethod(name, params);
            } catch (NoSuchMethodException staticAbsent) {
                return null;
            }
        }
    }

    private static @Nullable Field findAddedField(Class<?> type, String name) {
        Class<?> holder = FieldHolders.findHolderClassOf(type);
        if (holder == null) {
            return null;
        }
        try {
            return holder.getDeclaredField(name);
        } catch (NoSuchFieldException absent) {
            return null;
        }
    }

    private static List<Method> findAddedMethods(Class<?> type) {
        MethodHandles.Lookup side = Linker.findCurrentLookup(type);
        return side == null ? List.of() : Arrays.asList(side.lookupClass().getDeclaredMethods());
    }
}
