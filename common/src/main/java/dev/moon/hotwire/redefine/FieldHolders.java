package dev.moon.hotwire.redefine;

import com.google.common.collect.MapMaker;
import dev.moon.hotwire.classfile.ClassHeader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FieldHolders {
    private static final Logger LOGGER = LoggerFactory.getLogger(FieldHolders.class);

    record Holder(Class<?> type, MethodHandles.Lookup lookup, WeakIdentityMap instances,
            AtomicReference<@Nullable Holder> previous, @Nullable BiConsumer<Object, Object> initInstance,
            Map<Object, Boolean> awaiting, Set<String> restarted, AtomicBoolean started, AtomicBoolean starting,
            OffValues left) {
    }

    record OffValues(WeakIdentityMap ofObjects, Map<String, OffValue> statics) {
        static OffValues of() {
            return new OffValues(new WeakIdentityMap(), new ConcurrentHashMap<>());
        }
    }

    record OffValue(Class<?> type, Object value) {
    }

    private static @Nullable Holder findHolder(Class<?> target) {
        Linker.Link link = Linker.LINKS.get(target);
        return link == null ? null : link.holder;
    }

    private static @Nullable Consumer<Object> findCatchUp(Class<?> target) {
        Linker.Link link = Linker.LINKS.get(target);
        return link == null ? null : link.catchUp;
    }

    private static final Map<String, Set<String>> ADDED_BY_NAME = new ConcurrentHashMap<>();

    private static final Map<Class<?>, Class<?>> TARGET_OF = new MapMaker().weakKeys().makeMap();

    private static final Map<Field, Field> NOW = new ConcurrentHashMap<>();

    private static volatile boolean anyHolder;

    private record Fill(Class<?> type, Object instance, Object made) {
    }

    private static final ThreadLocal<Deque<Fill>> FILLING = ThreadLocal.withInitial(ArrayDeque::new);
    private FieldHolders() {
    }

    static void install(Class<?> target, byte @Nullable [] holderBytes, MethodHandles.Lookup host)
            throws IllegalAccessException {
        Holder previous = findHolder(target);

        Linker.link(target).catchUp = null;
        if (holderBytes == null) {
            return;
        }
        Set<String> names = new HashSet<>();
        Set<String> restarted = new HashSet<>();
        new ClassReader(holderBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public FieldVisitor visitField(int access, String field, String descriptor,
                    @Nullable String signature, @Nullable Object value) {
                names.add(field + descriptor);
                return new FieldVisitor(Opcodes.ASM9) {
                    @Override
                    public @Nullable AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        if (annotation.equals(StaleFields.RESTARTED)) {
                            restarted.add(field);
                        }
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_CODE);
        ADDED_BY_NAME.put(Type.getInternalName(target), Set.copyOf(names));

        holderBytes = Adoption.rewrite(holderBytes, Linker.getAdopted());
        MethodHandles.Lookup lookup = host.defineHiddenClass(holderBytes, true,
                MethodHandles.Lookup.ClassOption.NESTMATE);
        Class<?> type = lookup.lookupClass();
        Holder holder = new Holder(type, lookup, new WeakIdentityMap(), new AtomicReference<>(previous),
                initInstance(lookup, type, target), new MapMaker().weakKeys().makeMap(), Set.copyOf(restarted),
                new AtomicBoolean(), new AtomicBoolean(), OffValues.of());
        Linker.link(target).holder = holder;
        anyHolder = true;
        TARGET_OF.put(type, target);
        NOW.clear();
    }

    static void carryOver(Collection<Class<?>> targets) {
        targets.forEach(FieldCallSites::rebind);
        targets.forEach(FieldHolders::carryOver);
    }

    static void carryOver(Class<?> target) {
        Holder holder = findHolder(target);
        Holder last = holder == null ? null : holder.previous().get();
        if (holder == null || last == null) {
            return;
        }
        int[] failed = {0};
        last.instances().forEach((instance, earlier) -> {
            if (holder.instances().get(instance) == null) {
                Object other;
                try {
                    other = putFilled(holder, instance, makeHolder(holder.type()));
                } catch (RuntimeException | LinkageError e) {
                    if (failed[0]++ == 0) {
                        LOGGER.info("[Hotwire] the added fields of {} could not all be set up on objects made before"
                                + " them ({}); those start empty", target.getName(), e.toString());
                    }
                    other = null;
                }
                if (other == null) {
                    holder.awaiting().put(instance, Boolean.TRUE);
                }
            }
            saveOffValues(holder, last, instance, earlier);
        });
        carried = null;

        Holder before = last.started().get() ? null : last.previous().get();
        holder.previous().set(new Holder(last.type(), last.lookup(), new WeakIdentityMap(),
                new AtomicReference<>(before), last.initInstance(), new MapMaker().weakKeys().makeMap(),
                last.restarted(), last.started(), last.starting(),
                new OffValues(new WeakIdentityMap(), last.left().statics())));
    }

    private static void saveOffValues(Holder holder, Holder last, Object instance, Object earlier) {
        Map<String, OffValue> saved = new HashMap<>();
        if (last.left().ofObjects().get(instance) instanceof Map<?, ?> before) {
            before.forEach((name, value) -> saved.put((String) name, (OffValue) value));
        }
        readInto(saved, earlier.getClass(), earlier);
        dropDeclared(saved, holder.type(), false);
        if (!saved.isEmpty()) {
            holder.left().ofObjects().putIfAbsent(instance, saved);
        }
    }

    private static void saveOffStatics(Holder holder, Holder last) {
        Map<String, OffValue> saved = new HashMap<>(last.left().statics());
        readInto(saved, last.type(), null);
        putBack(saved, holder.type(), null, holder.restarted());
        dropDeclared(saved, holder.type(), true);
        holder.left().statics().putAll(saved);
    }

    private static void readInto(Map<String, OffValue> saved, Class<?> type, @Nullable Object source) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) != (source == null)) {
                continue;
            }
            try {
                field.setAccessible(true);
                Object value = field.get(source);
                if (value != null) {
                    saved.put(field.getName(), new OffValue(field.getType(), value));
                }
            } catch (ReflectiveOperationException | RuntimeException unread) {
            }
        }
    }

    private static void dropDeclared(Map<String, OffValue> saved, Class<?> type, boolean statics) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) == statics) {
                saved.remove(field.getName());
            }
        }
    }

    private static void putBack(Map<?, ?> saved, Class<?> type, @Nullable Object target, Set<String> restarted) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) != (target == null) || restarted.contains(field.getName())
                    || !(saved.get(field.getName()) instanceof OffValue off) || off.type() != field.getType()) {
                continue;
            }
            Object value = off.value();
            try {
                field.setAccessible(true);
                MethodHandle setter = DuckCalls.loosen(MethodHandles.lookup().unreflectSetter(field));
                if (target == null) {
                    call(setter, value);
                } else {
                    call(setter, target, value);
                }
            } catch (ReflectiveOperationException unset) {
            }
        }
    }

    public static int forgetInstances(Predicate<Object> gone) {
        int count = 0;
        for (Linker.Link link : Linker.LINKS.values()) {
            for (Holder holder = link.holder; holder != null; holder = holder.previous().get()) {
                count += holder.instances().removeIf(gone);
                holder.left().ofObjects().removeIf(gone);
            }
        }
        return count;
    }

    public static String describeStatics(Class<?> target) {
        return describeStaticsOf(target);
    }

    public static int countHolders(Class<?> target, boolean started) {
        int count = 0;
        for (Holder at = findHolder(target); at != null; at = at.previous().get()) {
            if (!started || at.started().get()) {
                count++;
            }
        }
        return count;
    }

    public static @Nullable Object findCarried(@Nullable Object running, Class<?> type, @Nullable Object fresh) {
        return type.isInstance(running) ? running : fresh;
    }

    private static String describeStaticsOf(Class<?> target) {
        Holder holder = findHolder(target);
        if (holder == null) {
            return "no holder";
        }
        StringBuilder out = new StringBuilder();
        for (Holder at = holder; at != null; at = at.previous().get()) {
            if (!out.isEmpty()) {
                out.append(" <- ");
            }
            out.append(at.type().getName().replaceAll(".*[$]hotwire[$]fields", "holder"))
                    .append(at.started().get() ? " started" : at.starting().get() ? " starting" : " unstarted");
            for (Field field : at.type().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(null);
                        out.append(' ').append(field.getName()).append('=')
                                .append(value == null ? "null" : value.getClass().getSimpleName());
                    } catch (IllegalAccessException | RuntimeException e) {
                        out.append(' ').append(field.getName()).append("=?");
                    }
                }
            }
        }
        return out.toString();
    }

    public static Set<String> findAddedFields(String internal) {
        return ADDED_BY_NAME.getOrDefault(internal, Set.of());
    }

    public static byte[] reachAdded(byte[] bytes) {
        if (ADDED_BY_NAME.isEmpty()) {
            return bytes;
        }
        Set<String> fields = new HashSet<>();
        ADDED_BY_NAME.values().forEach(fields::addAll);
        if (!namesAnyField(bytes, fields)) {
            return bytes;
        }
        Map<String, Set<String>> asked = new HashMap<>();
        Function<String, byte @Nullable []> read = classBytes;
        return ForeignFields.rewrite(bytes, owner -> asked.computeIfAbsent(owner,
                name -> findAddedThrough(name, FieldHolders::findAddedFields, read)));
    }

    static boolean namesAnyField(byte[] bytes, Set<String> fields) {
        ClassReader reader = new ClassReader(bytes);
        char[] text = new char[reader.getMaxStringLength()];
        for (int item = 1; item < reader.getItemCount(); item++) {
            int at = reader.getItem(item);
            if (at == 0 || reader.readByte(at - 1) != FIELD_REF) {
                continue;
            }
            int named = reader.getItem(reader.readUnsignedShort(at + 2));
            if (fields.contains(reader.readUTF8(named, text) + reader.readUTF8(named + 2, text))) {
                return true;
            }
        }
        return false;
    }

    private static final int FIELD_REF = 9;

    private static volatile Function<String, byte @Nullable []> classBytes = name -> null;

    public static void readBytesWith(Function<String, byte @Nullable []> bytes) {
        classBytes = bytes;
    }

    static Set<String> findAddedThrough(String owner, Function<String, Set<String>> added,
            Function<String, byte @Nullable []> bytesOf) {
        Set<String> found = new HashSet<>(added.apply(owner));
        Set<String> below = new HashSet<>();
        String at = owner;
        for (int depth = 0; depth < MOST_PARENTS; depth++) {
            byte[] bytes = bytesOf.apply(at);
            if (bytes == null) {
                break;
            }
            ClassHeader header = ClassHeader.of(bytes);
            header.fields().forEach(field -> below.add(field.name() + field.desc()));
            at = header.superName();
            if (at == null || at.startsWith("java/")) {
                break;
            }
            for (String field : added.apply(at)) {
                if (!below.contains(field)) {
                    found.add(field);
                }
            }
        }
        return found;
    }

    private static final int MOST_PARENTS = 64;

    static Class<?> findDeclaringOf(Class<?> target, String name) {
        for (Class<?> at = target; at != null; at = at.getSuperclass()) {
            Holder holder = findHolder(at);
            if (holder == null) {
                continue;
            }
            for (Field field : holder.type().getDeclaredFields()) {
                if (field.getName().equals(name)) {
                    return at;
                }
            }
        }
        return target;
    }

    private static volatile Predicate<Thread> gameThread = thread -> true;
    private static volatile Executor onGame = Runnable::run;

    public static void catchUpOn(Predicate<Thread> isGameThread, Executor game) {
        gameThread = isGameThread;
        onGame = game;
    }

    static boolean tryCatchUp(Class<?> target, Consumer<Object> catchUp, Object instance) {
        try {
            catchUp.accept(instance);
            return true;
        } catch (RuntimeException | LinkageError e) {
            Linker.Link link = Linker.link(target);
            Map<Object, Boolean> retrying;
            boolean first;
            synchronized (link) {
                retrying = link.retrying;
                if (retrying == null) {
                    retrying = new MapMaker().weakKeys().makeMap();
                    link.retrying = retrying;
                }
                first = !link.saidFailed;
                link.saidFailed = true;
            }
            retrying.put(instance, Boolean.TRUE);
            if (first) {
                LOGGER.info("[Hotwire] the hooks {} missed could not run on an object made before them yet ({}); it"
                        + " is tried again when a world opens", target.getName(), e.toString());
            }
            return false;
        }
    }

    public static int retryCatchUps() {
        int left = 0;
        boolean any = false;
        for (Map.Entry<Class<?>, Linker.Link> entry : Linker.LINKS.entrySet()) {
            Map<Object, Boolean> waiting = entry.getValue().retrying;
            if (waiting == null) {
                continue;
            }
            any = true;
            Consumer<Object> catchUp = entry.getValue().catchUp;
            for (Object instance : List.copyOf(waiting.keySet())) {
                waiting.remove(instance);
                if (catchUp != null && !tryCatchUp(entry.getKey(), catchUp, instance)) {
                    left++;
                }
            }
        }
        if (left == 0 && any) {
            for (Map.Entry<Class<?>, Linker.Link> entry : Linker.LINKS.entrySet()) {
                entry.getValue().retrying = null;
                Linker.dropIfEmpty(entry.getKey());
            }
            LOGGER.info("[Hotwire] the hooks that could not run before a world opened ran on their objects");
        }
        return left;
    }

    static void catchUpWith(Class<?> target, Consumer<Object> catchUp) {
        Linker.link(target).catchUp = catchUp;

        Holder holder = findHolder(target);
        if (holder != null) {
            for (Object instance : List.copyOf(holder.awaiting().keySet())) {
                if (holder.awaiting().remove(instance) != null) {
                    tryCatchUp(target, catchUp, instance);
                }
            }
        }
    }

    public static void markMaking(Class<?> target, Object instance) {
        Holder holder = findHolder(target);
        if (holder != null) {
            holder.awaiting().remove(instance);
            holder.instances().putIfAbsent(instance, makeHolder(holder.type()));
        }
    }

    public static void markMade(Class<?> target, Object instance) {
        Holder holder = findHolder(target);
        if (holder != null) {
            getHolderFor(holder, instance, true);
        }
    }

    static void startStatics(Class<?> target) {
        Holder holder = findHolder(target);
        if (holder != null && FieldSlots.isSetUp(target)) {
            startStatics(holder);
        }
    }

    static void startStatics(Holder holder) {
        if (holder.started().get()) {
            return;
        }

        synchronized (holder.type()) {
            if (holder.started().get() || !holder.starting().compareAndSet(false, true)) {
                return;
            }
            try {
                Holder last = holder.previous().get();
                try {
                    FieldAccess.initStatics(holder.lookup(), holder.type());
                } finally {
                    if (last != null) {
                        startStatics(last);
                        copyStatics(last.type(), holder.type(), holder.restarted());
                        saveOffStatics(holder, last);
                        holder.started().set(true);
                    }
                }
                holder.started().set(true);
            } finally {
                holder.starting().set(false);
            }
        }
    }

    static Field getCurrent(Field field) {
        if (!anyHolder) {
            return field;
        }
        Class<?> declaring = field.getDeclaringClass();
        Class<?> target = TARGET_OF.get(declaring);
        Holder now = target == null ? null : findHolder(target);
        if (now == null || now.type() == declaring) {
            return field;
        }
        return NOW.computeIfAbsent(field, old -> {
            try {
                Field same = now.type().getDeclaredField(old.getName());
                same.setAccessible(true);
                return same;
            } catch (NoSuchFieldException gone) {
                return old;
            }
        });
    }

    static @Nullable Holder snapshot(Class<?> target) {
        return findHolder(target);
    }

    static void restore(Class<?> target, @Nullable Holder holder) {
        Holder now = findHolder(target);
        if (now != null) {
            TARGET_OF.remove(now.type());
        }
        Linker.link(target).holder = holder;
        if (holder == null) {
            Linker.dropIfEmpty(target);
        } else {
            anyHolder = true;
            TARGET_OF.put(holder.type(), target);
        }
    }

    static void drop(Class<?> target) {
        Holder holder = findHolder(target);
        if (holder != null) {
            Linker.link(target).holder = null;
            TARGET_OF.remove(holder.type());
        }
        Linker.dropIfEmpty(target);
    }

    public static @Nullable Class<?> findHolderClassOf(Class<?> target) {
        Holder holder = findHolder(target);
        return holder == null ? null : holder.type();
    }

    static @Nullable Class<?> findTargetOfHolder(Class<?> type) {
        return anyHolder ? TARGET_OF.get(type) : null;
    }

    static boolean isHolderClass(Class<?> type) {
        return anyHolder && TARGET_OF.containsKey(type);
    }

    static Object getHolderOf(Class<?> holderClass, Object instance) {
        Class<?> target = TARGET_OF.get(holderClass);
        if (target == null) {
            throw new IllegalStateException("[Hotwire] " + holderClass.getName() + " holds no added fields");
        }
        return getHolderFor(getHolderOf(target), instance, false);
    }

    static Object getHolderFor(Holder holder, Object instance) {
        return getHolderFor(holder, instance, false);
    }

    private static Object getHolderFor(Holder holder, Object instance, boolean made) {
        if (made) {
            holder.awaiting().remove(instance);
        }
        Object found = holder.instances().get(instance);
        if (found == null) {
            found = findFilling(holder, instance);
        }
        if (found != null) {
            return found;
        }
        Object fresh = makeHolder(holder.type());
        found = putFilled(holder, instance, fresh);
        if (found != null) {
            return found;
        }
        Class<?> target = TARGET_OF.get(holder.type());
        if (made || target == null) {
            return fresh;
        }
        Consumer<Object> catchUp = findCatchUp(target);
        if (catchUp == null) {
            holder.awaiting().put(instance, Boolean.TRUE);

            catchUp = findCatchUp(target);
            if (catchUp == null || holder.awaiting().remove(instance) == null) {
                return fresh;
            }
        }
        catchUpOnTheRightThread(target, catchUp, instance);
        return fresh;
    }

    private static void catchUpOnTheRightThread(Class<?> target, Consumer<Object> catchUp, Object instance) {
        if (gameThread.test(Thread.currentThread())) {
            tryCatchUp(target, catchUp, instance);
        } else {
            onGame.execute(() -> tryCatchUp(target, catchUp, instance));
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static @Nullable Object findFilling(Holder holder, Object instance) {
        for (Fill fill : FILLING.get()) {
            if (fill.type() == holder.type() && fill.instance() == instance) {
                return fill.made();
            }
        }
        return null;
    }

    private static @Nullable Object putFilled(Holder holder, Object instance, Object fresh) {
        Deque<Fill> filling = FILLING.get();
        filling.push(new Fill(holder.type(), instance, fresh));
        Object before;
        try {
            fillHolder(holder, fresh, instance);
        } finally {
            filling.pop();
            before = holder.instances().putIfAbsent(instance, fresh);
        }
        return before;
    }

    private static void fillHolder(Holder holder, Object made, Object self) {
        RuntimeException thrown = null;
        LinkageError broken = null;
        if (holder.initInstance() != null) {
            try {
                holder.initInstance().accept(made, self);
            } catch (RuntimeException e) {
                thrown = e;
            } catch (LinkageError e) {
                broken = e;
            }
        }
        Holder before = holder.previous().get();
        Object earlier = before == null ? null : before.instances().get(self);
        if (earlier != null) {
            copyFields(earlier, made, holder.restarted());
        }
        if (before != null && before.left().ofObjects().get(self) instanceof Map<?, ?> left) {
            putBack(left, holder.type(), made, holder.restarted());
        }
        if (thrown != null) {
            throw thrown;
        }
        if (broken != null) {
            throw broken;
        }
    }

    private static @Nullable BiConsumer<Object, Object> initInstance(MethodHandles.Lookup lookup, Class<?> type,
            Class<?> target) {
        try {
            MethodHandle init = lookup.findStatic(type, FieldInitializers.INIT_INSTANCE,
                    MethodType.methodType(void.class, Object.class, target));
            MethodHandle plain = init.asType(TWO_OBJECTS);
            return (holder, instance) -> callWithTwo(plain, holder, instance);
        } catch (ReflectiveOperationException absent) {
            return null;
        }
    }

    static Holder getHolderOf(Class<?> target) {
        Holder holder = findHolder(target);
        if (holder == null) {
            throw new IllegalStateException("[Hotwire] no added fields are installed for " + target.getName());
        }
        return holder;
    }

    private static Object makeHolder(Class<?> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("[Hotwire] cannot make a holder of " + type.getName(), e);
        }
    }

    static Object copyOf(Object original) throws ReflectiveOperationException {
        Class<?> type = original.getClass();
        Object copy = Adoption.findFactory(type, Object.class.getDeclaredConstructor()).newInstance();
        for (Class<?> at = type; at != Object.class; at = at.getSuperclass()) {
            for (Field field : at.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    move(field, original, field, copy);
                }
            }
            Holder holder = findHolder(at);
            if (holder != null) {
                copyFields(getHolderFor(holder, original), getHolderFor(holder, copy, true), Set.of());
            }
        }
        return copy;
    }

    private record CarriedFields(Class<?> from, Class<?> to, Set<String> restarted, List<MethodHandle> moves) {
    }

    private static volatile @Nullable CarriedFields carried;

    private static void copyFields(Object from, Object to, Set<String> restarted) {
        CarriedFields fields = carried;
        if (fields == null || fields.from() != from.getClass() || fields.to() != to.getClass()
                || !fields.restarted().equals(restarted)) {
            fields = new CarriedFields(from.getClass(), to.getClass(), restarted,
                    findMoves(from.getClass(), to.getClass(), restarted));
            carried = fields;
        }
        for (MethodHandle move : fields.moves()) {
            callWithTwo(move, to, from);
        }
    }

    private static List<MethodHandle> findMoves(Class<?> from, Class<?> to, Set<String> restarted) {
        List<MethodHandle> moves = new ArrayList<>();
        for (Field field : to.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || restarted.contains(field.getName())) {
                continue;
            }
            try {
                Field old = from.getDeclaredField(field.getName());
                if (old.getType() == field.getType()) {
                    old.setAccessible(true);
                    field.setAccessible(true);

                    moves.add(MethodHandles.filterArguments(MethodHandles.lookup().unreflectSetter(field), 1,
                            MethodHandles.lookup().unreflectGetter(old)).asType(TWO_OBJECTS));
                }
            } catch (ReflectiveOperationException absent) {
            }
        }
        return List.copyOf(moves);
    }

    private static final MethodType TWO_OBJECTS = MethodType.methodType(void.class, Object.class, Object.class);

    @SuppressWarnings("checkstyle:IllegalCatch")
    private static void callWithTwo(MethodHandle handle, Object first, Object second) {
        try {
            handle.invokeExact(first, second);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    private static void copyStatics(Class<?> from, Class<?> to, Set<String> restarted) {
        for (Field field : to.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || restarted.contains(field.getName())) {
                continue;
            }
            try {
                Field old = from.getDeclaredField(field.getName());
                if (Modifier.isStatic(old.getModifiers()) && old.getType() == field.getType()) {
                    move(old, null, field, null);
                }
            } catch (ReflectiveOperationException absent) {
            }
        }
    }

    private static void move(Field from, @Nullable Object source, Field to, @Nullable Object target)
            throws IllegalAccessException {
        from.setAccessible(true);
        to.setAccessible(true);
        MethodHandle setter = DuckCalls.loosen(MethodHandles.lookup().unreflectSetter(to));
        Object value = from.get(source);
        if (target == null) {
            call(setter, value);
        } else {
            call(setter, target, value);
        }
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    static void call(MethodHandle handle, @Nullable Object... arguments) {
        try {
            handle.invokeWithArguments(arguments);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }
}
