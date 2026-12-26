package dev.moon.hotwire.redefine;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.WrongMethodTypeException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SkippedConstructorCalls {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkippedConstructorCalls.class);

    private static final int CAP = 1 << 17;
    private static final int PURGE_EVERY = 1 << 12;
    private static final MethodHandle RECORD;
    private static final Map<String, List<Call>> CALLS = new ConcurrentHashMap<>();

    private static final Set<String> FULL = ConcurrentHashMap.newKeySet();

    private static final Set<String> UNSET = ConcurrentHashMap.newKeySet();

    static {
        try {
            RECORD = MethodHandles.lookup().findStatic(SkippedConstructorCalls.class, "record",
                    MethodType.methodType(void.class, String.class, MethodHandle.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private SkippedConstructorCalls() {
    }

    private record Call(MethodHandle handler, WeakReference<Object> object, List<@Nullable Object> arguments) {
    }

    static MethodHandle makeStandIn(String mixin, MethodHandle handler, MethodType type) {
        return MethodHandles.insertArguments(RECORD, 0, mixin, handler)
                .asCollector(Object[].class, type.parameterCount()).asType(type);
    }

    @SuppressWarnings({"UnusedMethod", "checkstyle:IllegalCatch"})
    private static void record(String mixin, MethodHandle handler, Object[] arguments) {
        if (!isRecorded(mixin, handler, arguments)) {
            try {
                handler.invokeWithArguments(arguments);
            } catch (Throwable e) {
                LOGGER.warn("[Hotwire] {}'s constructor handler could not run for an object made as it came on",
                        mixin, e);
            }
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isRecorded(String mixin, MethodHandle handler, Object[] arguments) {
        List<Call> calls = CALLS.computeIfAbsent(mixin, any -> new ArrayList<>());
        synchronized (calls) {
            if (!HandlerGuards.isOff(mixin)) {
                return false;
            }
            if (CALLS.get(mixin) != calls) {
                return isRecorded(mixin, handler, arguments);
            }
            if (calls.size() >= CAP) {
                if (FULL.add(mixin)) {
                    LOGGER.warn("[Hotwire] {} skipped more constructors than are kept: at its on the objects made from"
                            + " here on go without its setup", mixin);
                }
                return true;
            }

            if (calls.size() % PURGE_EVERY == PURGE_EVERY - 1) {
                calls.removeIf(call -> call.object().refersTo(null));
            }
            List<@Nullable Object> rest = new ArrayList<>(Arrays.asList(arguments).subList(1, arguments.length));
            calls.add(new Call(handler, new WeakReference<>(arguments[0]), rest));
            return true;
        }
    }

    public static void dropClosedWorlds() {
        CALLS.values().forEach(calls -> {
            synchronized (calls) {
                calls.removeIf(SkippedConstructorCalls::isOfClosedWorld);
            }
        });
    }

    private static boolean isOfClosedWorld(Call call) {
        Object object = call.object().get();
        if (object == null || OffWindowObjects.isOfClosedWorld(object)) {
            return true;
        }
        for (Object argument : call.arguments()) {
            if (argument != null && OffWindowObjects.isOfClosedWorld(argument)) {
                return true;
            }
        }
        return false;
    }

    public static Set<String> takeUnset() {
        Set<String> taken = Set.copyOf(UNSET);
        UNSET.removeAll(taken);
        return taken;
    }

    @SuppressWarnings("checkstyle:IllegalCatch")
    static Set<String> replay(Set<String> mixins) {
        Set<String> unset = new HashSet<>();
        for (String mixin : mixins) {
            Set<String> threw = new HashSet<>();
            List<Call> calls = CALLS.remove(mixin);
            if (calls == null) {
                continue;
            }
            int run = 0;
            int failed = 0;
            Throwable first = null;
            synchronized (calls) {
                for (Call call : calls) {
                    Object object = call.object().get();
                    if (object == null) {
                        continue;
                    }
                    List<@Nullable Object> arguments = new ArrayList<>(call.arguments().size() + 1);
                    arguments.add(object);
                    arguments.addAll(call.arguments());
                    try {
                        call.handler().invokeWithArguments(arguments);
                        run++;
                    } catch (Throwable e) {
                        failed++;
                        threw.add(Type.getInternalName(object.getClass()));
                        first = first == null ? e : first;
                    }
                }
            }

            if (run == 0) {
                unset.addAll(threw);
            }
            if (failed > 0 && run == 0 && !isCallBroken(first)) {
                LOGGER.info("[Hotwire] {}'s constructor handler threw for each of {} objects made while it was off, the"
                        + " first with {}: those the game still uses are made again", mixin, failed, first);
            } else if (failed > 0 && run == 0) {
                LOGGER.warn("[Hotwire] {}'s constructor handler could not run for any of {} objects made while it was"
                        + " off", mixin, failed, first);
            } else if (run + failed > 0) {
                LOGGER.info("[Hotwire] {}'s constructor handler ran for {} objects made while it was off, {} failed{}",
                        mixin, run, failed, first == null ? "" : ", the first with " + first);
            }
        }
        UNSET.addAll(unset);
        return unset;
    }

    static boolean isCallBroken(@Nullable Throwable thrown) {
        return thrown instanceof LinkageError || thrown instanceof WrongMethodTypeException
                || thrown instanceof ClassCastException;
    }
}
