package dev.moon.hotwire.fabric.registration;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import org.jspecify.annotations.Nullable;

public interface CommandsExtension {
    @Nullable CommandDispatcher<CommandSourceStack> hotwire$getFullTree();

    void hotwire$makeTrees();
}
