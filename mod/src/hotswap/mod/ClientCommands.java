package hotswap.mod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import hotswap.agent.HotswapAgent;

/**
 * Client-side slash commands: /hotswap load <jar>, /hotswap unload <mod id>, /hotswap list.
 * The jar names in the mods folder are offered as the chat's autofill.
 * Registered on Forge's RegisterCommandsEvent, so it works in singleplayer (the integrated
 * server runs the command) and on servers that have this mod.
 */
final class ClientCommands {

    private ClientCommands() {
    }

    static void register() {
        try {
            ClassLoader loader = ClientCommands.class.getClassLoader();
            Class<?> eventC = Class.forName("net.minecraftforge.event.RegisterCommandsEvent", false, loader);
            Class<?> busC = Class.forName("net.minecraftforge.eventbus.api.IEventBus", false, loader);
            Class<?> priorityC = Class.forName("net.minecraftforge.eventbus.api.EventPriority", false, loader);
            Object bus = Class.forName("net.minecraftforge.common.MinecraftForge", true, loader).getField("EVENT_BUS").get(null);
            Object normal = priorityC.getField("NORMAL").get(null);
            Consumer<Object> listener = ClientCommands::onRegister;
            busC.getMethod("addListener", priorityC, boolean.class, Class.class, Consumer.class)
                    .invoke(bus, normal, false, eventC, listener);
            HotswapAgent.log("Commands: /hotswap is registered on RegisterCommandsEvent (load, unload).");
        } catch (ClassNotFoundException e) {
            HotswapAgent.log("Commands: RegisterCommandsEvent not found, /hotswap not registered.");
        } catch (Throwable t) {
            HotswapAgent.log("Commands: could not register /hotswap (" + t + ")");
        }
    }

    @SuppressWarnings("unchecked")
    private static void onRegister(Object event) {
        try {
            CommandDispatcher<Object> dispatcher = (CommandDispatcher<Object>) event.getClass()
                    .getMethod("getDispatcher").invoke(event);
            LiteralArgumentBuilder<Object> hotswap = LiteralArgumentBuilder.literal("hotswap");
            hotswap.then(LiteralArgumentBuilder.<Object>literal("load")
                    .then(RequiredArgumentBuilder.<Object, String>argument("jar", StringArgumentType.word())
                            .suggests(ClientCommands::suggestJars)
                            .executes(ctx -> {
                                String jar = ctx.getArgument("jar", String.class);
                                runAsync(() -> loadJar(jar));
                                return 1;
                            })));
            hotswap.then(LiteralArgumentBuilder.<Object>literal("unload")
                    .then(RequiredArgumentBuilder.<Object, String>argument("modid", StringArgumentType.word())
                            .executes(ctx -> {
                                String id = ctx.getArgument("modid", String.class);
                                runAsync(() -> unloadMod(id));
                                return 1;
                            })));
            hotswap.executes(ctx -> {
                Reply.send("Usage: /hotswap load <jar>, /hotswap unload <mod id>");
                return 1;
            });
            dispatcher.register(hotswap);
        } catch (Throwable t) {
            HotswapAgent.log("Commands: registering /hotswap failed (" + t + ")");
        }
    }

    /** Live loads take a while and must not block the server or game thread. */
    private static void runAsync(Runnable task) {
        Thread t = new Thread(task, "Hotswap-Command");
        t.setDaemon(true);
        t.start();
    }

    /** Autofill: the jars in the mods folder. */
    private static CompletableFuture<Suggestions> suggestJars(Object context, SuggestionsBuilder builder) {
        for (String name : listLiveJars()) {
            builder.suggest(name);
        }
        return builder.buildFuture();
    }

    static List<String> listLiveJars() {
        List<String> names = new ArrayList<String>();
        Path dir = liveDir();
        if (!Files.isDirectory(dir)) {
            return names;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".jar"))
                    .sorted()
                    .forEach(names::add);
        } catch (IOException e) {
            HotswapAgent.log("Commands: could not list " + dir + " (" + e + ")");
        }
        return names;
    }

    private static Path liveDir() {
        return Paths.get(System.getProperty("user.dir")).resolve("mods");
    }

    private static void loadJar(String name) {
        Path jar = liveDir().resolve(name);
        if (!name.endsWith(".jar") || !Files.isRegularFile(jar)) {
            Reply.send("No jar named " + name + " in the mods folder. Type /hotswap load and press Tab to see the list.");
            return;
        }
        Reply.send("Loading " + name + " live. See hotswap-agent.log.");
        try {
            LiveLoader.scan(jar);
        } catch (Throwable t) {
            HotswapAgent.log("Live command failed: " + t);
        }
    }

    private static void unloadMod(String id) {
        Reply.send("Unloading " + id + " live. See hotswap-agent.log.");
        try {
            LiveRegister.unload(id);
        } catch (Throwable t) {
            HotswapAgent.log("Live command failed: " + t);
        }
    }
}
