package dev.moon.hotwire.fabric.mixin.core.client;

//? if >=1.21.10 {
import dev.moon.hotwire.fabric.update.OldKeyCategories;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(KeyMapping.Category.class)
public abstract class KeyMappingCategoryMixin {
    @Shadow
    @Final
    private static List<KeyMapping.Category> SORT_ORDER;

    @Inject(method = "register(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/KeyMapping$Category;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void hotwire$keepOwnCategory(Identifier id, CallbackInfoReturnable<KeyMapping.Category> cir) {
        int at = SORT_ORDER.indexOf(new KeyMapping.Category(id));
        if (at >= 0 && OldKeyCategories.isOwn(SORT_ORDER.get(at), KeyMappingAccessor.hotwire$getAll().values())) {
            cir.setReturnValue(SORT_ORDER.get(at));
        }
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public abstract class KeyMappingCategoryMixin {
}
*///?}
