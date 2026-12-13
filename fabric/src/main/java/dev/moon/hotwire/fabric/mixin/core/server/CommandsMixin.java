package dev.moon.hotwire.fabric.mixin.core.server;

//? if >=26.4 {
/*import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.CommandDispatcher;
import dev.moon.hotwire.fabric.registration.CommandRecorder;
import dev.moon.hotwire.fabric.registration.CommandsExtension;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.SuggestionBox;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
*///?}
import dev.moon.hotwire.fabric.GameParts;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Commands.class)
//? if >=26.4 {
/*public abstract class CommandsMixin implements CommandsExtension {
    @Shadow
    @Final
    @Mutable
    private SuggestionBox suggestionBox;

    @Shadow
    @Final
    @Mutable
    private ParseBox parseBox;

    @Unique
    private @Nullable CommandDispatcher<CommandSourceStack> hotwire$fullTree;

    @Group(name = "keepFullTree")
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/SuggestionBox;"
            + "fromFullTree(Lcom/mojang/brigadier/CommandDispatcher;)Lnet/minecraft/commands/SuggestionBox;"))
    private SuggestionBox hotwire$keepFullTree(CommandDispatcher<CommandSourceStack> tree,
            Operation<SuggestionBox> original) {
        this.hotwire$fullTree = tree;
        return CommandRecorder.callForServerTree(() -> original.call(tree));
    }

    @Group(name = "copyUnrecorded")
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/ParseBox;"
            + "fromFullTree(Lcom/mojang/brigadier/CommandDispatcher;)Lnet/minecraft/commands/ParseBox;"))
    private ParseBox hotwire$copyUnrecorded(CommandDispatcher<CommandSourceStack> tree, Operation<ParseBox> original) {
        return CommandRecorder.callForServerTree(() -> original.call(tree));
    }

    @Group(name = "takeOffModsOut")
    @Inject(method = "sendCommands", at = @At("HEAD"))
    private void hotwire$takeOffModsOut(ServerPlayer player, CallbackInfo ci) {
        CommandDispatcher<CommandSourceStack> tree = this.hotwire$fullTree;
        if (tree != null && GameParts.getCommands().takeOutOf(tree, false)) {
            this.hotwire$makeTrees();
        }
    }

    @Override
    public @Nullable CommandDispatcher<CommandSourceStack> hotwire$getFullTree() {
        return this.hotwire$fullTree;
    }

    @Override
    public void hotwire$makeTrees() {
        CommandDispatcher<CommandSourceStack> tree = this.hotwire$fullTree;
        if (tree != null) {
            this.suggestionBox = CommandRecorder.callForServerTree(() -> SuggestionBox.fromFullTree(tree));
            this.parseBox = CommandRecorder.callForServerTree(() -> ParseBox.fromFullTree(tree));
        }
    }
}
*///?} else {
public abstract class CommandsMixin {
    @Group(name = "takeOffModsOut2")
    @Inject(method = "sendCommands", at = @At("HEAD"))
    private void hotwire$takeOffModsOut(ServerPlayer player, CallbackInfo ci) {
        GameParts.getCommands().takeOutOf(((Commands) (Object) this).getDispatcher(), false);
    }
}
//?}
