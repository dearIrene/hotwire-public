package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.jvm.LoadedClassList;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Lambdas;
import dev.moon.hotwire.registration.Owners;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.OutputStream;
import java.io.Writer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.nio.channels.WritableByteChannel;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ConnectionLambdas {
    private static final int WRITER_STEPS = 200;

    private static final int MOST = 30_000;

    private static final Logger LOGGER = LoggerFactory.getLogger(ConnectionLambdas.class);

    private enum Kind { LEFT, ARRAY, MAP, COLLECTION, OBJECT }

    private record Shape(Kind kind, List<FieldSlots.Slot> fields) {
    }

    private static final Shape LEFT = new Shape(Kind.LEFT, List.of());

    private final Instrumentation instrumentation;
    private final Lambdas lambdas;

    private final Function<Set<String>, Set<String>> patchedBy;
    private final Function<String, @Nullable Class<?>> findLoaded;
    private final IdentityHashMap<Class<?>, Shape> shapes = new IdentityHashMap<>();

    private final IdentityHashMap<Class<?>, Boolean> merged = new IdentityHashMap<>();

    public ConnectionLambdas(Instrumentation instrumentation, Function<Set<String>, Set<String>> patchedBy,
            Function<String, @Nullable Class<?>> findLoaded) {
        this.instrumentation = instrumentation;
        this.lambdas = new Lambdas(instrumentation);
        this.patchedBy = patchedBy;
        this.findLoaded = findLoaded;
    }

    public synchronized Set<String> findAmong(Set<String> asked) {
        Set<String> mods = new HashSet<>();
        Deque<Object> next = new ArrayDeque<>();
        try {
            for (Channel channel : NetworkHandlers.findChannels()) {
                for (Map.Entry<String, ChannelHandler> handler : channel.pipeline()) {
                    String owner = Owners.findModOf(handler.getValue().getClass());
                    if (handler.getValue() instanceof Connection) {
                        continue;
                    }
                    if (owner != null && asked.contains(owner) && Owners.isRecordedMod(owner)
                            && (channel instanceof EmbeddedChannel || isWriting(handler.getValue()))) {
                        if (mods.add(owner)) {
                            LOGGER.info("[Hotwire] a connection's packets run through {}'s handler {}", owner,
                                    handler.getKey());
                        }
                    } else {
                        this.offer(handler.getValue(), next);
                    }
                }
            }
            if (!next.isEmpty() && this.patchesListener(asked) && this.hasLambdaOf(asked)) {
                this.walk(next, mods);
            }
        } finally {
            this.shapes.clear();
            this.merged.clear();
        }
        mods.retainAll(asked);
        return mods;
    }

    private boolean patchesListener(Set<String> asked) {
        for (String name : this.patchedBy.apply(asked)) {
            Class<?> loaded = this.findLoaded.apply(name);
            if (loaded != null && PacketListener.class.isAssignableFrom(loaded)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasLambdaOf(Set<String> asked) {
        for (Class<?> type : LoadedClassList.of(this.instrumentation)) {
            try {
                String mod = type.isHidden() ? this.findListenerMod(type) : null;
                if (mod != null && asked.contains(mod)) {
                    return true;
                }
            } catch (RuntimeException | LinkageError e) {
                return true;
            }
        }
        return false;
    }

    private void walk(Deque<Object> next, Set<String> mods) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (!next.isEmpty() && seen.size() < MOST) {
            Object one = next.poll();
            if (!seen.add(one)) {
                continue;
            }
            try {
                this.look(one, mods, next);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            }
        }
    }

    private void look(Object one, Set<String> mods, Deque<Object> next) throws ReflectiveOperationException {
        Shape shape = this.shapeOf(one);
        switch (shape.kind()) {
            case ARRAY -> {
                for (Object item : (Object[]) one) {
                    this.offer(item, next);
                }
            }
            case MAP -> ((Map<?, ?>) one).forEach((key, value) -> {
                this.offer(key, next);
                this.offer(value, next);
            });
            case COLLECTION -> ((Collection<?>) one).forEach(item -> this.offer(item, next));
            case OBJECT -> {
                if (one.getClass().isHidden()) {
                    this.tell(one.getClass(), mods);
                }
                for (FieldSlots.Slot field : shape.fields()) {
                    this.offer(field.get(one), next);
                }
            }
            case LEFT -> { }
        }
    }

    private void tell(Class<?> type, Set<String> mods) {
        String mod = this.findListenerMod(type);
        if (mod != null && mods.add(mod)) {
            LOGGER.info("[Hotwire] a connection's packets run through {}'s {}", mod, type.getName());
        }
    }

    private @Nullable String findListenerMod(Class<?> type) {
        Class<?> host = type.getNestHost();
        return PacketListener.class.isAssignableFrom(host) && (Linker.findSpunBody(type) != null
                || this.merged.computeIfAbsent(host, ConnectionLambdas::hasMergedLambdas))
                ? this.lambdas.findModOf(type) : null;
    }

    private Shape shapeOf(Object one) {
        Class<?> type = one.getClass();
        Shape shape = this.shapes.get(type);
        if (shape == null) {
            shape = type.getName().startsWith("java.lang.") ? LEFT
                    : one instanceof Object[] ? new Shape(Kind.ARRAY, List.of())
                    : one instanceof Map<?, ?> ? new Shape(Kind.MAP, List.of())
                    : one instanceof Collection<?> ? new Shape(Kind.COLLECTION, List.of())
                    : type.isHidden() || isFollowed(one) ? new Shape(Kind.OBJECT,
                            Fields.getReferenceFields(type, false).stream().filter(field -> !field.isPlainOnly())
                                    .toList())
                    : LEFT;
            this.shapes.put(type, shape);
        }
        return shape;
    }

    private void offer(@Nullable Object value, Deque<Object> next) {
        if (value != null && this.shapeOf(value).kind() != Kind.LEFT) {
            next.add(value);
        }
    }

    private static boolean hasMergedLambdas(Class<?> host) {
        try {
            for (Method method : host.getDeclaredMethods()) {
                if (method.getName().contains("$lambda$")) {
                    return true;
                }
            }
            return false;
        } catch (LinkageError e) {
            return true;
        }
    }

    private static boolean isWriting(Object handler) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> next = new ArrayDeque<>(List.of(handler));
        for (int steps = 0; !next.isEmpty() && steps < WRITER_STEPS; steps++) {
            Object one = next.poll();
            if (one instanceof OutputStream || one instanceof Writer || one instanceof WritableByteChannel) {
                return true;
            }
            String name = one.getClass().getName();
            if (!seen.add(one) || name.startsWith("java.") || GameNames.isMinecraft(name)) {
                continue;
            }
            for (FieldSlots.Slot field : Fields.getReferenceFields(one.getClass(), false)) {
                try {
                    Object value = field.get(one);
                    if (value != null) {
                        next.add(value);
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                }
            }
        }
        return false;
    }

    private static boolean isFollowed(Object one) {
        String name = one.getClass().getName();
        return GameNames.isGame(name)
                && !(one instanceof PacketListener) && !(one instanceof HolderLookup.Provider)
                && !(one instanceof Registry<?>) && !(one instanceof Level) && !(one instanceof Entity)
                && !(one instanceof BlockableEventLoop<?>);
    }
}
