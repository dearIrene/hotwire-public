package dev.moon.hotwire.fabric.rebuild;

import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.FieldReferences;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LiveCancellers {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveCancellers.class);
    private static final String REGISTRAR = "com.bawnorton.mixinsquared.canceller.MixinCancellerRegistrar";
    private static volatile boolean toldUnknown;

    private LiveCancellers() {
    }

    public static boolean shouldCancel(List<String> targets, String mixin) {
        boolean before = Tripwire.markHotwireWork(true);
        try {
            return askRegistrar(targets, mixin) || askEntrypoints(targets, mixin) || askTakenOut(targets, mixin);
        } finally {
            Tripwire.markHotwireWork(before);
        }
    }

    private static boolean askRegistrar(List<String> targets, String mixin) {
        try {
            for (Method ask : Class.forName(REGISTRAR, true, LiveCancellers.class.getClassLoader()).getMethods()) {
                if (!ask.getName().equals("shouldCancel")) {
                    continue;
                }
                Class<?>[] takes = ask.getParameterTypes();
                if (takes.length == 2 && takes[0] == List.class && takes[1] == String.class) {
                    return Boolean.TRUE.equals(ask.invoke(null, targets, mixin));
                }
                if (takes.length == 3 && takes[0] == List.class && takes[1] == String.class
                        && takes[2] == Consumer.class) {
                    return Boolean.TRUE.equals(ask.invoke(null, targets, mixin, (Consumer<String>) name -> { }));
                }
            }

            if (!toldUnknown) {
                toldUnknown = true;
                LOGGER.warn("[Hotwire] MixinSquared's cancellers cannot be asked: its registrar has no shouldCancel"
                        + " Hotwire knows");
            }
            return false;
        } catch (ClassNotFoundException absent) {
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LOGGER.warn("[Hotwire] MixinSquared's cancellers could not be asked about {}: {}", mixin, e.toString());
            return false;
        }
    }

    private static boolean askEntrypoints(List<String> targets, String mixin) {
        for (EntrypointContainer<Object> container : FabricLoader.getInstance()
                .getEntrypointContainers("mixinsquared", Object.class)) {
            try {
                Object entry = container.getEntrypoint();
                Method ask = findAsk(entry);
                if (ask != null && Boolean.TRUE.equals(ask.invoke(entry, targets, mixin))) {
                    return true;
                }
            } catch (InvocationTargetException | IllegalAccessException | RuntimeException | LinkageError e) {
                if (e instanceof UnsupportedClassVersionError) {
                    LOGGER.info("[Hotwire] {}'s canceller could not be asked about {}: {}",
                            container.getProvider().getMetadata().getId(), mixin, e.toString());
                } else {
                    LOGGER.warn("[Hotwire] {}'s canceller could not be asked about {}: {}",
                            container.getProvider().getMetadata().getId(), mixin, e.toString());
                }
            }
        }
        return false;
    }

    private static boolean askTakenOut(List<String> targets, String mixin) {
        for (Object taken : FieldReferences.findTakenOutOfComingOn()) {
            Method ask = findAsk(taken);
            try {
                if (ask != null && Boolean.TRUE.equals(ask.invoke(taken, targets, mixin))) {
                    return true;
                }
            } catch (InvocationTargetException | IllegalAccessException | RuntimeException | LinkageError e) {
                LOGGER.warn("[Hotwire] a canceller still out could not be asked about {}: {}", mixin, e.toString());
            }
        }
        return false;
    }

    private static final ClassValue<Optional<Method>> ASKS = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            return Optional.ofNullable(findAskOf(type));
        }
    };

    private static @Nullable Method findAsk(Object entry) {
        return ASKS.get(entry.getClass()).orElse(null);
    }

    private static @Nullable Method findAskOf(Class<?> entry) {
        for (Class<?> type : entry.getInterfaces()) {
            try {
                return type.getMethod("shouldCancel", List.class, String.class);
            } catch (NoSuchMethodException | LinkageError none) {
            }
        }
        try {
            return entry.getMethod("shouldCancel", List.class, String.class);
        } catch (NoSuchMethodException | LinkageError none) {
            return null;
        }
    }
}
