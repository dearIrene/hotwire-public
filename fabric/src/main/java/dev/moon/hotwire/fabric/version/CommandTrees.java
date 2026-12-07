package dev.moon.hotwire.fabric.version;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.CommandBuildContext;
import org.jspecify.annotations.Nullable;
//? if >=26.4 {
/*import dev.moon.hotwire.fabric.mixin.core.commands.CommandBoxAccessor;
import dev.moon.hotwire.fabric.registration.CommandsExtension;
*///?}

public final class CommandTrees {
    private CommandTrees() {
    }

    public static @Nullable CommandDispatcher<?> findServerTree(IntegratedServer server) {
        //? if >=26.4 {
        /*return ((CommandsExtension) server.getCommands()).hotwire$getFullTree();
        *///?} else {
        return server.getCommands().getDispatcher();
        //?}
    }

    public static void makeServerTrees(IntegratedServer server) {
        //? if >=26.4 {
        /*((CommandsExtension) server.getCommands()).hotwire$makeTrees();
        *///?}
    }

    public static RootCommandNode<?> findSuggestionRoot(ClientPacketListener connection) {
        //? if >=26.4 {
        /*return ((CommandBoxAccessor) connection.commandSuggestions()).hotwire$getDispatcher().getRoot();
        *///?} else {
        return connection.getCommands().getRoot();
        //?}
    }

    public static CommandBuildContext makeBuildContext(ClientPacketListener connection) {
        //? if >=26.4 {
        /*return CommandBuildContext.simple(connection.enabledFeatures());
        *///?} else {
        return CommandBuildContext.simple(connection.registryAccess(), connection.enabledFeatures());
        //?}
    }
}
