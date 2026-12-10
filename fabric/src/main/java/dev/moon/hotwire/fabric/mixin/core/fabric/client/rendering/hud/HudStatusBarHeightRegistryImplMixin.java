package dev.moon.hotwire.fabric.mixin.core.fabric.client.rendering.hud;

//? if >=1.21.6 {
import dev.moon.hotwire.fabric.version.StatusBarHeights;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.rendering.v1.hud.StatusBarHeightProvider;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
//?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.rendering.hud.HudStatusBarHeightRegistryImpl", remap = false)
public abstract class HudStatusBarHeightRegistryImplMixin {
    //? if >=1.21.6 {
    @Group(name = "wrapHeight")
    @ModifyVariable(method = {"addLeft", "addRight"}, at = @At("HEAD"), argsOnly = true)
    private static StatusBarHeightProvider hotwire$wrapHeight(StatusBarHeightProvider provider, Identifier id) {
        return StatusBarHeights.wrap(id, provider);
    }

    @ModifyVariable(method = {"replaceLeft", "replaceRight"}, at = @At("HEAD"), argsOnly = true, require = 0)
    private static Function<StatusBarHeightProvider, StatusBarHeightProvider> hotwire$wrapReplacer(
            Function<StatusBarHeightProvider, StatusBarHeightProvider> replacer, Identifier id) {
        return StatusBarHeights.wrapReplacer(id, replacer);
    }
    //?}
}
