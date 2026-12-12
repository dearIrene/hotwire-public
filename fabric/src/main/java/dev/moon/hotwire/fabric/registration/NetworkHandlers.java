package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.fabric.mixin.core.network.ConnectionAccessor;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.RegistrationJournal;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class NetworkHandlers {
    private static final Logger LOGGER = LoggerFactory.getLogger(NetworkHandlers.class);

    private static final @Nullable VarHandle ADDED = findAddedHandle();

    private static final String DECODER = "decoder";
    private static final String ENCODER = "encoder";

    private record Removal(Channel channel, String name, ChannelHandler handler, @Nullable String previous,
            @Nullable String next) implements RegistrationJournal.Take {
        @Override
        public void restore() {
            ChannelPipeline pipeline = this.channel.pipeline();
            if (pipeline.get(this.name) != null) {
                return;
            }
            if (ADDED != null && this.handler instanceof ChannelHandlerAdapter adapter) {
                ADDED.set(adapter, false);
            }
            if (this.previous != null && pipeline.get(this.previous) != null) {
                pipeline.addAfter(this.previous, this.name, this.handler);
            } else if (this.next != null && pipeline.get(this.next) != null) {
                pipeline.addBefore(this.next, this.name, this.handler);
            } else {
                pipeline.addLast(this.name, this.handler);
            }
        }

        @Override
        public String describe() {
            return "the network handler " + this.name + " of " + this.channel;
        }

        @Override
        public boolean isStale() {
            return !this.channel.isOpen();
        }
    }

    private NetworkHandlers() {
    }

    public static void takeOut(Collection<String> mods) {
        for (Channel channel : findChannels()) {
            ChannelPipeline pipeline = channel.pipeline();
            List<String> names = pipeline.names();
            for (int i = 0; i < names.size(); i++) {
                ChannelHandler handler = pipeline.get(names.get(i));
                String mod = handler == null ? null : Owners.findModOf(handler.getClass());
                if (handler == null || mod == null || !mods.contains(mod)) {
                    continue;
                }
                try {
                    pipeline.remove(handler);
                } catch (NoSuchElementException closedMeanwhile) {
                    continue;
                }
                GameRegistrations.getJournal().addTake(mod, new Removal(channel, names.get(i), handler,
                        i > 0 ? names.get(i - 1) : null,
                        i + 1 < names.size() ? names.get(i + 1) : null));
                LOGGER.info("[Hotwire] {}'s network handler {} is taken out of {}", mod, names.get(i), channel);
            }
        }
    }

    public static @Nullable String findOnWireAmong(Collection<String> mods) {
        ClientPacketListener listener = Minecraft.getInstance().getConnection();
        if (listener == null || listener.getConnection().isMemoryConnection()) {
            return null;
        }
        Channel channel = findChannel(listener.getConnection());
        if (channel == null || !channel.isOpen()) {
            return null;
        }
        List<String> names = channel.pipeline().names();
        int game = Math.max(names.indexOf(DECODER), names.indexOf(ENCODER));
        for (int i = 0; i < game; i++) {
            ChannelHandler handler = channel.pipeline().get(names.get(i));
            String mod = handler == null ? null : Owners.findModOf(handler.getClass());
            if (mod != null && mods.contains(mod)) {
                return mod;
            }
        }
        return null;
    }

    public static @Nullable Channel findChannel(Connection connection) {
        if ((Object) connection instanceof ConnectionAccessor accessor) {
            return accessor.hotwire$getChannel();
        }
        noteMissing(Connection.class);
        for (Field field : Connection.class.getDeclaredFields()) {
            if (field.getType() == Channel.class && !Modifier.isStatic(field.getModifiers())) {
                try {
                    field.setAccessible(true);
                    return (Channel) field.get(connection);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private static final Set<Class<?>> NOTED = ConcurrentHashMap.newKeySet();

    public static void noteMissing(Class<?> type) {
        if (NOTED.add(type)) {
            LOGGER.warn("[Hotwire] {} was loaded without Hotwire's changes to it, by {}, with {}", type.getName(),
                    type.getClassLoader() == null ? "the boot loader" : type.getClassLoader().getClass().getName(),
                    Arrays.toString(type.getInterfaces()));
        }
    }

    public static boolean hasLostConnection(String mod) {
        return GameRegistrations.getJournal().hasTake(mod,
                one -> one instanceof Removal removal && !removal.channel().isOpen());
    }

    static List<Channel> findChannels() {
        List<Connection> connections = new ArrayList<>();
        Minecraft client = Minecraft.getInstance();
        ClientPacketListener listener = client.getConnection();
        if (listener != null) {
            connections.add(listener.getConnection());
        }
        connections.addAll(LiveConnections.findServerSide());
        List<Channel> channels = new ArrayList<>();
        for (Connection connection : connections) {
            Channel channel = findChannel(connection);
            if (channel != null && channel.isOpen()) {
                channels.add(channel);
            }
        }
        return channels;
    }

    private static @Nullable VarHandle findAddedHandle() {
        try {
            return MethodHandles.privateLookupIn(ChannelHandlerAdapter.class, MethodHandles.lookup())
                    .findVarHandle(ChannelHandlerAdapter.class, "added", boolean.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[Hotwire] a network handler that is not shareable cannot go back after an off", e);
            return null;
        }
    }

    public static List<Object> findPipelineObjects() {
        List<Object> found = new ArrayList<>();
        for (Channel channel : findChannels()) {
            for (Map.Entry<String, ChannelHandler> handler : channel.pipeline()) {
                if (GameNames.isMinecraft(handler.getValue().getClass().getName())) {
                    found.add(handler.getValue());
                    found.addAll(Fields.findBelow(handler.getValue(), 2,
                            type -> GameNames.isMinecraft(type.getName())));
                }
            }
        }
        return found;
    }
}
