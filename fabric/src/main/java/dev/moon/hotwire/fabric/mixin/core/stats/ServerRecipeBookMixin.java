package dev.moon.hotwire.fabric.mixin.core.stats;

//? if >=1.21.6 {
import dev.moon.hotwire.fabric.OffModProgress;
import dev.moon.hotwire.fabric.version.Spellings;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceKey;
import net.minecraft.stats.ServerRecipeBook;
import net.minecraft.world.item.crafting.Recipe;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerRecipeBook.class)
public abstract class ServerRecipeBookMixin {
    @Unique
    private @Nullable List<ResourceKey<Recipe<?>>> hotwire$known;
    @Unique
    private @Nullable List<ResourceKey<Recipe<?>>> hotwire$highlight;

    @Inject(method = "loadUntrusted", at = @At("HEAD"), require = 0)
    private void hotwire$carryOffMods(ServerRecipeBook.Packed packed, Predicate<ResourceKey<Recipe<?>>> known,
            CallbackInfo ci) {
        OffModProgress.read();
        this.hotwire$known = hotwire$findCarried(packed.known(), known);
        this.hotwire$highlight = hotwire$findCarried(packed.highlight(), known);
    }

    @Unique
    private static List<ResourceKey<Recipe<?>>> hotwire$findCarried(List<ResourceKey<Recipe<?>>> all,
            Predicate<ResourceKey<Recipe<?>>> known) {
        List<ResourceKey<Recipe<?>>> carried = new ArrayList<>();
        for (ResourceKey<Recipe<?>> key : all) {
            if (!known.test(key) && OffModProgress.isOfOffMod(Spellings.getKeyId(key).getNamespace())) {
                carried.add(key);
            }
        }
        return carried;
    }

    @Inject(method = "pack", at = @At("RETURN"), cancellable = true, require = 0)
    private void hotwire$writeCarried(CallbackInfoReturnable<ServerRecipeBook.Packed> cir) {
        List<ResourceKey<Recipe<?>>> known = this.hotwire$known == null ? List.of() : this.hotwire$known;
        List<ResourceKey<Recipe<?>>> highlight = this.hotwire$highlight == null ? List.of() : this.hotwire$highlight;
        if (known.isEmpty() && highlight.isEmpty()) {
            return;
        }
        ServerRecipeBook.Packed packed = cir.getReturnValue();
        cir.setReturnValue(new ServerRecipeBook.Packed(packed.settings(), hotwire$join(packed.known(), known),
                hotwire$join(packed.highlight(), highlight)));
    }

    @Unique
    private static List<ResourceKey<Recipe<?>>> hotwire$join(List<ResourceKey<Recipe<?>>> written,
            List<ResourceKey<Recipe<?>>> carried) {
        List<ResourceKey<Recipe<?>>> all = new ArrayList<>(written);
        carried.stream().filter(key -> !written.contains(key)).forEach(all::add);
        return all;
    }

    @Inject(method = "copyOverData", at = @At("TAIL"), require = 0)
    private void hotwire$carryOver(ServerRecipeBook from, CallbackInfo ci) {
        ServerRecipeBookMixin other = (ServerRecipeBookMixin) (Object) from;
        this.hotwire$known = other.hotwire$known;
        this.hotwire$highlight = other.hotwire$highlight;
    }
}
//?} else {
/*import net.minecraft.stats.ServerRecipeBook;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ServerRecipeBook.class)
public abstract class ServerRecipeBookMixin {
}
*///?}
