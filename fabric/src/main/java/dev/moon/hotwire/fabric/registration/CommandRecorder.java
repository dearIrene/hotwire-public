package dev.moon.hotwire.fabric.registration;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import dev.moon.hotwire.fabric.GameParts;
import dev.moon.hotwire.fabric.version.CommandTrees;
import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.registration.CallerOwner;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.RecorderSupport;
import dev.moon.hotwire.registration.ValueOwners;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CommandRecorder {
    private static final Logger LOGGER = LoggerFactory.getLogger(CommandRecorder.class);

    private static final ThreadLocal<Boolean> ASKING = ThreadLocal.withInitial(() -> false);

    private static final int DEPTH = 8;

    private CommandRecorder() {
    }

    public interface DispatcherRoot {
        boolean hotwire$isOfDispatcher();

        void hotwire$markOfDispatcher();
    }

    private static final ThreadLocal<Boolean> SERVER_TREE = ThreadLocal.withInitial(() -> false);

    public static void runForServerTree(Runnable reading) {
        callForServerTree(() -> {
            reading.run();
            return Boolean.TRUE;
        });
    }

    public static <T> T callForServerTree(Supplier<T> reading) {
        boolean was = SERVER_TREE.get();
        SERVER_TREE.set(true);
        try {
            return reading.get();
        } finally {
            SERVER_TREE.set(was);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    public static void onAdded(RootCommandNode<?> root, CommandNode<?> node) {
        if (Minecraft.getInstance() == null) {
            return;
        }
        if (SERVER_TREE.get() || root.getChild(node.getName()) != node || !RecorderSupport.isFirst(node)
                || isSuggestionTree(root)) {
            return;
        }
        CallerOwner.Owner caller = RecorderSupport.findOwner();
        String owner = findOwner(findModsRun(node), caller == null ? null : caller.mod());

        if (owner != null && !Tripwire.isWatched(owner) && !GameParts.getCommands().isGoingOff(owner)) {
            LOGGER.debug("[Hotwire] /{} journaled as {}'s, registered on {}", node.getName(), owner,
                    Thread.currentThread().getName());
            CommandDispatcher<?> client = CommandRegistration.findClientDispatcher();
            RecorderSupport.recordAs(owner, node, new CommandRegistration(root, node.getName(), owner,
                    client != null && client.getRoot() == root));
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isSuggestionTree(RootCommandNode<?> root) {
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        if (connection == null) {
            return false;
        }
        if (ASKING.get()) {
            return true;
        }
        ASKING.set(true);
        try {
            return CommandTrees.findSuggestionRoot(connection) == root;
        } finally {
            ASKING.set(false);
        }
    }

    private static @Nullable String findOwner(Set<String> runs, @Nullable String caller) {
        List<String> libraries = new ArrayList<>();
        for (String mod : runs) {
            if (!Owners.isRecordedMod(mod) || mod.equals(caller)) {
                continue;
            }
            if (!Owners.getCallers().isLibrary(mod)) {
                return mod;
            }
            libraries.add(mod);
        }
        return caller != null || libraries.isEmpty() ? caller : libraries.getFirst();
    }

    public static Set<String> findModsRun(CommandNode<?> node) {
        return findModsRun(node, DEPTH);
    }

    static Set<String> findModsBelow(CommandNode<?> node) {
        return findModsRun(node, Integer.MAX_VALUE);
    }

    private static Set<String> findModsRun(CommandNode<?> node, int depth) {
        Set<String> mods = new LinkedHashSet<>();
        collect(node, depth, mods, Collections.newSetFromMap(new IdentityHashMap<>()));
        return mods;
    }

    private static void collect(CommandNode<?> node, int depth, Set<String> mods, Set<CommandNode<?>> seen) {
        if (depth == 0 || !seen.add(node)) {
            return;
        }
        List<@Nullable Object> code = new ArrayList<>(List.of(node.getRequirement()));
        code.add(node.getCommand());
        code.add(node.getRedirectModifier());
        if (node instanceof ArgumentCommandNode<?, ?> argument) {
            code.add(argument.getCustomSuggestions());
            code.add(argument.getType());
        }
        for (Object one : code) {
            if (one != null) {
                addModsOf(one, mods);
            }
        }
        CommandNode<?> redirect = node.getRedirect();
        if (redirect != null && !(redirect instanceof RootCommandNode<?>)) {
            collect(redirect, depth - 1, mods, seen);
        }
        for (CommandNode<?> child : node.getChildren()) {
            collect(child, depth - 1, mods, seen);
        }
    }

    private static @Nullable String findCodeMod(Class<?> type) {
        return Owners.findCodeMod(type);
    }

    private static void addModsOf(Object code, Set<String> mods) {
        String mod = findCodeMod(code.getClass());
        if (mod != null) {
            mods.add(mod);
        }
        if (!ValueOwners.isLambda(code)) {
            return;
        }
        for (FieldSlots.Slot field : Fields.getReferenceFields(code.getClass(), false)) {
            Object captured;
            try {
                captured = field.get(code);
            } catch (IllegalAccessException | RuntimeException e) {
                continue;
            }
            if (captured == null) {
                continue;
            }
            Class<?> type;
            if (captured instanceof Member member) {
                type = member.getDeclaringClass();
            } else {
                type = captured instanceof Class<?> named ? named : captured.getClass();
            }
            String capturedMod = findCodeMod(type);
            if (capturedMod != null) {
                mods.add(capturedMod);
            }
        }
    }
}
