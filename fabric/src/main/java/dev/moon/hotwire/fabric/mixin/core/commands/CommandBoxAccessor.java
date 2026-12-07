package dev.moon.hotwire.fabric.mixin.core.commands;

//? if >=26.4 {
/*import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(CommandBox.class)
public interface CommandBoxAccessor {
    @Accessor("dispatcher")
    CommandDispatcher<?> hotwire$getDispatcher();
}
*///?} else {
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public interface CommandBoxAccessor {
}
//?}
