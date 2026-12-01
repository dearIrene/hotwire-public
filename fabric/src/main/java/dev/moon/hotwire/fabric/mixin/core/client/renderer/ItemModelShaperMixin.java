package dev.moon.hotwire.fabric.mixin.core.client.renderer;

//? if <1.21.4 {
/*import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.client.renderer.ItemModelShaper;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "net.minecraft.client.renderer.ItemModelShaper")
public abstract class ItemModelShaperMixin {
    //? if <1.21.4 {
    /*@Shadow
    @Final
    private Int2ObjectMap<ModelResourceLocation> shapes;

    @org.spongepowered.asm.mixin.injection.Group(name = "nameAddedItems")
    @Inject(method = "rebuildCache", at = @At("HEAD"))
    private void hotwire$nameAddedItems(CallbackInfo ci) {
        for (Item item : BuiltInRegistries.ITEM) {
            if (item != Items.AIR && !this.shapes.containsKey(Item.getId(item))) {
                ((ItemModelShaper) (Object) this).register(item,
                        ModelResourceLocation.inventory(BuiltInRegistries.ITEM.getKey(item)));
            }
        }
    }
    *///?}
}
