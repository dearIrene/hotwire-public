package dev.moon.hotwire.redefine;

import com.google.common.collect.MapMaker;
import dev.moon.hotwire.redefine.InitHookReplay.Due;
import dev.moon.hotwire.report.Causes;
import dev.moon.hotwire.seam.Games;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class InitHookRuns {
    private static final Logger LOGGER = LoggerFactory.getLogger(InitHookRuns.class);
    private static volatile BooleanSupplier isLaterAllowed = () -> false;
    private static volatile Consumer<Runnable> joinsLater = Runnable::run;
    private static volatile Supplier<List<Object>> heldByWorld = List::of;

    private static volatile @Nullable List<IntSupplier> waitingLate;
    private static volatile Consumer<Runnable> asAtStart = Runnable::run;

    private static final Map<Class<?>, Due> WAITING = new LinkedHashMap<>();

    private static final Map<String, Set<Object>> ALIVE_AT_OFF = new ConcurrentHashMap<>();

    private static volatile Set<String> comingOn = Set.of();

    private static volatile boolean saidBefore;

    private static volatile boolean joinLeft;

    private static final AtomicReference<@Nullable Throwable> FAILURE = new AtomicReference<>();

    public static void setSaidBefore(boolean said) {
        saidBefore = said;
    }

    private InitHookRuns() {
    }

    public static void beginSwitch(Set<String> switched, Set<String> onAfter, Function<String, Set<String>> targetsOf) {
        Set<String> coming = new HashSet<>();
        List<String> going = new ArrayList<>();
        for (String id : switched) {
            if (onAfter.contains(id)) {
                coming.add(id);
            } else {
                going.add(id);
            }
        }
        comingOn = Set.copyOf(coming);
        joinLeft = false;
        if (going.isEmpty()) {
            return;
        }
        List<Object> made = InitHookReplay.getLongLived();
        for (String mod : going) {
            Set<String> targets = targetsOf.apply(mod);
            Set<Object> alive = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());
            for (Object one : made) {
                if (isOfAny(one.getClass(), targets)) {
                    alive.add(one);
                }
            }
            ALIVE_AT_OFF.put(mod, alive);
        }
    }

    private static boolean isOfAny(Class<?> type, Set<String> targets) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            if (targets.contains(Type.getInternalName(at))) {
                return true;
            }
        }
        return false;
    }

    static boolean isAliveAtOff(Object one) {
        for (String mod : comingOn) {
            Set<Object> alive = ALIVE_AT_OFF.get(mod);
            if (alive != null && alive.contains(one)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Consumer<Object> asConsumer(MethodHandle method) {
        return MethodHandleProxies.asInterfaceInstance(Consumer.class, method);
    }

    public static int run(Map<Class<?>, Due> hooked) {
        Map<Class<?>, Due> now = new LinkedHashMap<>();
        synchronized (WAITING) {
            hooked.forEach((type, due) -> {
                String mod = Tripwire.findOwner(type);
                if (mod != null && !ReplacedStatics.isOnAfterSwitch(mod)) {
                    WAITING.put(type, due);
                    LOGGER.info("[Hotwire] the setup of {} waits for {} to come back on", type.getName(), mod);
                } else {
                    WAITING.remove(type);
                    now.put(type, due);
                }
            });
        }

        Tripwire.markCatchingUp(true);
        try {
            return runNow(now);
        } finally {
            Tripwire.markCatchingUp(false);
        }
    }

    public static boolean takeJoinLeft() {
        boolean left = joinLeft;
        joinLeft = false;
        return left;
    }

    public static @Nullable Throwable takeFailure() {
        return FAILURE.getAndSet(null);
    }

    public static boolean isAnswer(Throwable thrown) {
        return Causes.findInnermost(thrown).getClass().getName().endsWith(".callback.CancellationException");
    }

    public static boolean hasWaiting() {
        synchronized (WAITING) {
            return !WAITING.isEmpty();
        }
    }

    public static int runWaiting(Predicate<String> on, Consumer<Runnable> onGameThread) {
        Map<Class<?>, Due> due = new LinkedHashMap<>();
        synchronized (WAITING) {
            WAITING.entrySet().removeIf(entry -> {
                String mod = Tripwire.findOwner(entry.getKey());
                boolean back = mod == null || (on.test(mod) && !Tripwire.isWatched(mod));
                if (back) {
                    due.put(entry.getKey(), entry.getValue());
                }
                return back;
            });
        }
        if (due.isEmpty()) {
            return 0;
        }
        LOGGER.info("[Hotwire] the setups that waited for their mods run now: {}", due.keySet());
        AtomicInteger failed = new AtomicInteger();
        ReplacedStatics.runInOneWalk(onGameThread, () -> failed.addAndGet(runNow(due)));
        return failed.get();
    }

    public static void runAsAtStartWith(Consumer<Runnable> runner) {
        asAtStart = runner;
    }

    public static boolean isAdding() {
        return saidBefore;
    }

    static boolean isBringingIn() {
        return isAdding() && !comingOn.isEmpty();
    }

    private static int runNow(Map<Class<?>, Due> hooked) {
        if (hooked.isEmpty()) {
            return 0;
        }
        AtomicInteger failed = new AtomicInteger();
        asAtStart.accept(() -> failed.set(runNowAsAtStart(hooked)));
        return failed.get();
    }

    private static int runNowAsAtStart(Map<Class<?>, Due> hooked) {
        List<Object> made = InitHookReplay.getLongLived();
        List<Class<?>> order = new ArrayList<>(hooked.keySet());
        order.sort(Comparator.comparingInt(type -> {
            for (int at = 0; at < made.size(); at++) {
                if (type.isInstance(made.get(at))) {
                    return at;
                }
            }
            return made.size();
        }));
        int failed = 0;
        for (Class<?> type : order) {
            failed += run(type, Objects.requireNonNull(hooked.get(type)), List.of(), false, true);
            failed += ChangedStatics.run(type, Objects.requireNonNull(hooked.get(type)).statics(),
                    InitHookReplay.getStatics());
        }
        Map<Class<?>, List<Object>> objects = new LinkedHashMap<>();
        for (Class<?> type : order) {
            List<Object> ofType = findObjectsOf(type, made);
            if (ofType.isEmpty()) {
                ofType = findObjectsOf(type, heldByWorld.get());
            }
            objects.put(type, ofType);
            failed += runEarlyOnce(type, Objects.requireNonNull(hooked.get(type)), ofType);
            failed += run(type, Objects.requireNonNull(hooked.get(type)), ofType, true);
        }
        for (Class<?> type : order) {
            failed += run(type, Objects.requireNonNull(hooked.get(type)), List.of(), false);
        }

        boolean said = waitingLate == null;
        IntSupplier late = () -> {
            AtomicInteger lateFailed = new AtomicInteger();
            List<Class<?>> joins = new ArrayList<>();
            for (Class<?> type : order) {
                if (isJoinsAlone(type, Objects.requireNonNull(hooked.get(type)))) {
                    joins.add(type);
                }
            }
            asAtStart.accept(() -> {
                for (Class<?> type : order) {
                    if (!joins.contains(type)) {
                        lateFailed.addAndGet(runLate(type, Objects.requireNonNull(hooked.get(type)),
                                objects.getOrDefault(type, List.of()), said));
                    }
                }
            });

            if (!joins.isEmpty()) {
                joinsLater.accept(() -> asAtStart.accept(() -> joins.forEach(type -> {
                    Due due = Objects.requireNonNull(hooked.get(type));
                    Object server = Games.getNow().findWorldServer();
                    if (server != null && type.isInstance(server)) {
                        ((Executor) server).execute(() -> runLate(type, due, List.of(server), said));
                    } else if (!Games.getNow().getJoinMethods(Type.getInternalName(type)).isEmpty()) {
                        runLate(type, due, objects.getOrDefault(type, List.of()), said);
                    }
                })));
            }
            return lateFailed.get();
        };
        List<IntSupplier> waiting = waitingLate;
        if (waiting != null) {
            waiting.add(late);
            return failed;
        }
        return failed + late.getAsInt();
    }

    public static List<IntSupplier> beginWaitingLate() {
        List<IntSupplier> waiting = new ArrayList<>();
        waitingLate = waiting;
        return waiting;
    }

    public static void endWaitingLate() {
        waitingLate = null;
    }

    public static int runLoadFinishedAfter(IntSupplier early, Runnable between, Consumer<Runnable> afterReload) {
        List<IntSupplier> waiting = new ArrayList<>();
        waitingLate = waiting;
        int failed;
        try {
            failed = early.getAsInt();
        } finally {
            waitingLate = null;
        }
        if (failed > 0) {
            return failed;
        }
        between.run();
        if (waiting.isEmpty()) {
            return failed;
        }

        AtomicInteger late = new AtomicInteger();
        afterReload.accept(() -> waiting.forEach(each -> late.addAndGet(each.getAsInt())));
        return failed + late.get();
    }

    private static List<Object> findObjectsOf(Class<?> type, List<Object> made) {
        List<Object> ofType = new ArrayList<>();

        Object[] constants = type.getEnumConstants();
        if (constants != null) {
            ofType.addAll(List.of(constants));
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.addAll(ofType);
        for (Object one : made) {
            if (type.isInstance(one) && seen.add(one)) {
                ofType.add(one);
            }
        }
        return ofType;
    }

    private static boolean isJoinsAlone(Class<?> type, Due due) {
        if (due.lateOnObjects().isEmpty() && due.lateOnClass().isEmpty()) {
            return false;
        }
        Set<String> keys = new HashSet<>(due.lateOnObjects());
        keys.addAll(due.lateOnClass());
        return isJoinsAlone(Type.getInternalName(type), keys);
    }

    private static boolean isJoinsMissed(String name, List<String> missed) {
        Set<String> joins = Games.getNow().getJoinMethods(name);
        return missed.stream().allMatch(line -> joins.stream().anyMatch(
                join -> line.startsWith(name + "." + join + " ran before ")));
    }

    private static boolean isJoinsAlone(String name, Set<String> keys) {
        for (String key : keys) {
            if (!InitHookReplay.JOINS.contains(name + " " + key)) {
                return false;
            }
        }
        return true;
    }

    static boolean hasAnyOf(Class<?> type, List<String> keys) {
        Set<String> names = new HashSet<>();
        try {
            for (Method method : type.getDeclaredMethods()) {
                names.add(method.getName());
            }
        } catch (LinkageError | RuntimeException e) {
            return true;
        }
        for (String key : keys) {
            int end = key.indexOf('(');
            String name = (end < 0 ? key : key.substring(0, end)).strip();
            int space = name.lastIndexOf(' ');
            if (names.contains(space < 0 ? name : name.substring(space + 1))) {
                return true;
            }
        }
        return false;
    }

    private static int runLate(Class<?> type, Due due, List<Object> objects, boolean said) {
        if (due.lateOnObjects().isEmpty() && due.lateOnClass().isEmpty()) {
            return 0;
        }
        String name = Type.getInternalName(type);
        MethodHandles.Lookup side = Linker.findCurrentLookup(type);
        if (side == null) {
            LOGGER.error("[Hotwire] {} has no sidecar for the load hooks it missed: {}", name, due.lateOnObjects());
            return 1;
        }
        try {
            if (!due.lateOnObjects().isEmpty()) {
                Consumer<Object> hooks = asConsumer(side.findStatic(side.lookupClass(), InitHookReplay.LATE_ON_OBJECTS,
                        MethodType.methodType(void.class, type)).asType(MethodType.methodType(void.class,
                                Object.class)));
                objects.forEach(hooks);
                due.lateOnObjects().forEach(key -> InitHookReplay.RUN.add(name + " " + key));
            }
            if (!due.lateOnClass().isEmpty()) {
                MethodHandleProxies.asInterfaceInstance(Runnable.class, side.findStatic(side.lookupClass(),
                        InitHookReplay.LATE_ON_CLASS, MethodType.methodType(void.class))).run();
                due.lateOnClass().forEach(key -> InitHookReplay.RUN.add(name + " " + key));
            }
            LOGGER.info("[Hotwire] {} ran the hooks it missed once the resources loaded, on {} objects: {}", name,
                    objects.size(), due.lateOnObjects().isEmpty() ? due.lateOnClass() : due.lateOnObjects());
            return 0;
        } catch (NoSuchMethodException | NoSuchMethodError e) {
            List<String> keys = new ArrayList<>(due.lateOnObjects());
            keys.addAll(due.lateOnClass());
            if (!hasAnyOf(type, keys)) {
                LOGGER.info("[Hotwire] the load hooks {} of {} left the class with their mod, so they do not run"
                        + " late", keys, name);
                return 0;
            }
            LOGGER.error("[Hotwire] the load hooks {} of {} could not run for the moments they missed",
                    due.lateOnObjects(), name, e);
            return 1;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            List<String> keys = new ArrayList<>(due.lateOnObjects());
            keys.addAll(due.lateOnClass());

            if (isJoinsAlone(name, Set.copyOf(keys))) {
                if (said) {
                    joinLeft = true;
                }
                LOGGER.info("[Hotwire] the join hooks {} of {} could not run inside this world ({}, at the root {});"
                        + " they run as a world is next joined", keys, name, e, Causes.findInnermost(e).toString());
                return 0;
            }
            sayFailed("load hooks", due.lateOnObjects(), name, e);
            return 1;
        }
    }

    public static void runJoinsWith(Consumer<Runnable> later) {
        joinsLater = later;
    }

    public static void catchUpLaterWhile(BooleanSupplier noWorld) {
        isLaterAllowed = noWorld;
    }

    public static void findHeldByWorldWith(Supplier<List<Object>> held) {
        heldByWorld = held;
    }

    public static ConstructedFields.Unmade findUnset(Map<Class<?>, Due> hooked, Predicate<Class<?>> worldObject,
            boolean inWorld, Predicate<Class<?>> alive) {
        List<String> lines = new ArrayList<>();
        boolean reopenFixes = true;
        List<Object> made = InitHookReplay.getLongLived();
        for (Map.Entry<Class<?>, Due> entry : hooked.entrySet()) {
            Class<?> type = entry.getKey();

            boolean world = worldObject.test(type) && !holdsAny(made, type);
            Set<String> unset = entry.getValue().unset();

            Set<String> late = new HashSet<>(entry.getValue().onObjects());
            late.addAll(entry.getValue().lateOnObjects());
            late.removeAll(entry.getValue().succeeding());
            boolean lateOnWorld = world && inWorld && !late.isEmpty();
            if ((unset.isEmpty() && !lateOnWorld) || (world && !inWorld)) {
                continue;
            }
            String name = Type.getInternalName(type);
            if (!alive.test(type)) {
                LOGGER.info("[Hotwire] no object of {} is alive: its hooks have none made before them", name);
                continue;
            }
            lines.add(unset.isEmpty() ? "objects of " + name + " made with this world before its hooks would be"
                    + " caught up late, with the state they gathered since: " + entry.getValue().onObjects()
                    : "objects of " + name + " made before its hooks would go without " + new TreeSet<>(unset) + " ("
                    + String.join("; ", entry.getValue().missed()) + ")");
            reopenFixes &= world;
        }
        return new ConstructedFields.Unmade(lines, !lines.isEmpty() && reopenFixes);
    }

    private static boolean holdsAny(List<Object> objects, Class<?> type) {
        for (Object one : objects) {
            if (type.isInstance(one)) {
                return true;
            }
        }
        return false;
    }

    private static final Map<Due, Boolean> EARLY_RAN = new MapMaker().weakKeys().makeMap();

    public static int runBeforeStart(Map<Class<?>, Due> hooked) {
        AtomicInteger failed = new AtomicInteger();
        asAtStart.accept(() -> {
            List<Object> made = InitHookReplay.getLongLived();
            hooked.forEach((type, due) -> {
                String mod = Tripwire.findOwner(type);

                if (!due.earlyOnObjects().isEmpty() && (mod == null || ReplacedStatics.isOnAfterSwitch(mod))) {
                    failed.addAndGet(runEarlyOnce(type, due, findObjectsOf(type, made)));
                }
            });
        });
        return failed.get();
    }

    private static int runEarlyOnce(Class<?> type, Due due, List<Object> objects) {
        if (due.earlyOnObjects().isEmpty() || EARLY_RAN.put(due, Boolean.TRUE) != null) {
            return 0;
        }
        return run(type, due, objects, true, true);
    }

    private static int run(Class<?> type, Due due, List<Object> objects, boolean onObjects) {
        return run(type, due, objects, onObjects, false);
    }

    private static Map<Field, Object> readLists(Class<?> type) throws IllegalAccessException {
        Map<Field, Object> lists = new LinkedHashMap<>();
        Map<String, Object> own = new HashMap<>();
        Class<?> holder = FieldHolders.findHolderClassOf(type);
        for (Class<?> declaring : holder == null ? List.of(type) : List.of(type, holder)) {
            for (Field field : ReplacedStatics.listFields(declaring)) {
                if (Modifier.isStatic(field.getModifiers()) && List.class.isAssignableFrom(field.getType())
                        && field.trySetAccessible()) {
                    Object list = field.get(null);
                    list = list == null ? own.get(field.getName()) : list;
                    if (list != null) {
                        own.put(field.getName(), list);
                        lists.put(field, list);
                    }
                }
            }
        }
        return lists;
    }

    @SuppressWarnings("ReferenceEquality")
    private static void followLists(Map<Field, Object> before) throws IllegalAccessException {
        IdentityHashMap<Object, Object> replaced = new IdentityHashMap<>();
        for (Map.Entry<Field, Object> entry : before.entrySet()) {
            Object now = entry.getKey().get(null);
            if (now != null && now != entry.getValue()) {
                replaced.put(entry.getValue(), now);
            }
        }
        ReplacedStatics.follow(replaced);
    }

    private static int run(Class<?> type, Due due, List<Object> objects, boolean onObjects, boolean early) {
        String name = Type.getInternalName(type);
        Set<String> keys = early ? (onObjects ? due.earlyOnObjects() : due.earlyOnClass())
                : onObjects ? due.onObjects() : due.onClass();
        if (onObjects && !early && !due.missed().isEmpty() && !objects.isEmpty()) {
            List<Object> without = new ArrayList<>();
            for (Object one : objects) {
                if (!isAliveAtOff(one)) {
                    without.add(one);
                }
            }
            if (Games.getNow().getReloads().isRebuiltWhilePaused(type)) {
                LOGGER.info("[Hotwire] {} objects of {} were made before hooks that read their moment's arguments,"
                        + " and the switch builds its objects again with them: {}", objects.size(), name,
                        due.missed());
            } else if (without.isEmpty()) {
                LOGGER.info("[Hotwire] {} objects of {} were alive at the mod's last off: their moments passed with its"
                        + " hooks, or before it was there, as was said then: {}", objects.size(), name, due.missed());
            } else if (saidBefore) {
                LOGGER.info("[Hotwire] {} objects of {} made before them go without hooks that read their moment's"
                        + " arguments, as the add's window said: {}", without.size(), name, due.missed());
            } else if (isJoinsMissed(name, due.missed())) {
                if (waitingLate == null) {
                    joinLeft = true;
                }
                LOGGER.info("[Hotwire] {} was joined without the hooks {}; they run as a world is next joined", name,
                        due.missed());
            } else {
                LOGGER.warn("[Hotwire] {} objects of {} made before them go without hooks that read their moment's"
                        + " arguments: {}", without.size(), name, due.missed());
            }
        }
        if (onObjects && objects.isEmpty() && (!keys.isEmpty() || (!early && !due.missed().isEmpty()))) {
            LOGGER.info("[Hotwire] {} gained hooks for objects made before them, and none of its objects is among the"
                    + " game's long-lived ones: {}", name, keys.isEmpty() ? due.missed() : keys);
        }
        if (keys.isEmpty()) {
            return 0;
        }
        MethodHandles.Lookup side = Linker.findCurrentLookup(type);
        if (side == null) {
            LOGGER.error("[Hotwire] {} has no sidecar for the hooks it missed: {}", name, keys);
            return 1;
        }
        try {
            if (onObjects) {
                Consumer<Object> hooks = asConsumer(side.findStatic(side.lookupClass(),
                        early ? InitHookReplay.EARLY_ON_OBJECTS : InitHookReplay.ON_OBJECTS,
                        MethodType.methodType(void.class, type)).asType(MethodType.methodType(void.class,
                                Object.class)));

                Map<Object, Boolean> ranOn = new MapMaker().weakKeys().makeMap();
                Consumer<Object> each = object -> {
                    if (ranOn.put(object, Boolean.TRUE) == null) {
                        hooks.accept(object);
                    }
                };

                FieldHolders.catchUpWith(type, each);
                if (objects.isEmpty()) {
                    keys.forEach(key -> InitHookReplay.RUN.add(name + " " + key));
                    return 0;
                }

                boolean later = isLaterAllowed.getAsBoolean();
                for (Object object : objects) {
                    FieldHolders.markMade(type, object);
                    if (later) {
                        FieldHolders.tryCatchUp(type, each, object);
                    } else {
                        each.accept(object);
                    }
                }
            } else if (!FieldSlots.isSetUp(type)) {
                keys.forEach(key -> InitHookReplay.RUN.add(name + " " + key));
                LOGGER.info("[Hotwire] {} is not set up yet; its own setup runs the hooks {}", name, keys);
                return 0;
            } else {
                Map<Field, Object> before = readLists(type);
                MethodHandleProxies.asInterfaceInstance(Runnable.class, side.findStatic(side.lookupClass(),
                        early ? InitHookReplay.EARLY_ON_CLASS : InitHookReplay.ON_CLASS,
                        MethodType.methodType(void.class))).run();
                followLists(before);
            }
            keys.forEach(key -> InitHookReplay.RUN.add(name + " " + key));
            LOGGER.info("[Hotwire] {} ran the hooks it missed {}: {}", name, onObjects ? "on " + objects.size()
                    + " objects made before them" : "once", keys);
            return 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (isJoinsAlone(name, keys)) {
                if (waitingLate == null) {
                    joinLeft = true;
                }
                LOGGER.info("[Hotwire] the join hooks {} of {} could not run inside this world ({}, at the root {});"
                        + " they run as a world is next joined", keys, name, e, Causes.findInnermost(e).toString());
                return 0;
            }

            String cast = Causes.findInnermost(e) instanceof ClassCastException failed ? failed.getMessage() : null;
            if (cast != null && cast.indexOf('(') > 0) {
                LOGGER.info("[Hotwire] the hooks' cast failed with the classes {}", cast.substring(cast.indexOf('(')));
            }
            sayFailed("hooks", keys, name, e);
            return 1;
        }
    }

    private static void sayFailed(String what, Collection<String> keys, String name, Throwable thrown) {
        FAILURE.set(thrown);
        if (saidBefore && isAnswer(thrown)) {
            LOGGER.info("[Hotwire] the {} {} of {} answer for a moment only a start has: {}", what, keys, name,
                    Causes.findInnermost(thrown).toString());
            return;
        }
        LOGGER.error("[Hotwire] the {} {} of {} could not run for the moments they missed", what, keys, name, thrown);
    }
}
