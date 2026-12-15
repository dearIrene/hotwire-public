package dev.moon.hotwire.fabric.mixin.core.stats;

//? if <1.21.6 {
/*import dev.moon.hotwire.fabric.OffModProgress;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.stats.ServerRecipeBook;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerRecipeBook.class)
public abstract class ServerRecipeBookTagsMixin {
    @Unique
    private static final String[] LISTS = {"recipes", "toBeDisplayed"};
    @Shadow
    public abstract CompoundTag toNbt();

    @Unique
    private @Nullable List<List<String>> hotwire$carried;

    @Unique
    private @Nullable CompoundTag hotwire$loading;

    @ModifyVariable(method = "fromNbt", at = @At("HEAD"), argsOnly = true, require = 0)
    private CompoundTag hotwire$noteLoading(CompoundTag tag) {
        this.hotwire$loading = tag;
        return tag;
    }

    @Inject(method = "fromNbt", at = @At("TAIL"), require = 0)
    private void hotwire$carryOffMods(CallbackInfo ci) {
        CompoundTag tag = this.hotwire$loading;
        this.hotwire$loading = null;
        if (tag == null) {
            return;
        }
        OffModProgress.read();
        this.hotwire$carried = List.of(List.of(), List.of());
        CompoundTag kept = this.toNbt();
        Set<String> taken = new HashSet<>();
        for (String list : LISTS) {
            taken.addAll(hotwire$read(kept.get(list)));
        }
        List<List<String>> carried = new ArrayList<>();
        for (String list : LISTS) {
            List<String> names = new ArrayList<>();
            for (String name : hotwire$read(tag.get(list))) {
                int colon = name.indexOf(':');
                if (!taken.contains(name) && colon > 0 && OffModProgress.isOfOffMod(name.substring(0, colon))) {
                    names.add(name);
                }
            }
            carried.add(names);
        }
        this.hotwire$carried = carried;
    }

    @Inject(method = "toNbt", at = @At("RETURN"), require = 0)
    private void hotwire$writeCarried(CallbackInfoReturnable<CompoundTag> cir) {
        CompoundTag written = cir.getReturnValue();
        List<List<String>> carried = this.hotwire$carried;
        for (int at = 0; carried != null && at < LISTS.length; at++) {
            if (carried.get(at).isEmpty()) {
                continue;
            }
            Tag there = written.get(LISTS[at]);
            ListTag list = there instanceof ListTag listed ? listed : new ListTag();
            List<String> has = hotwire$read(list);
            carried.get(at).stream().filter(name -> !has.contains(name))
                    .forEach(name -> list.add(StringTag.valueOf(name)));
            written.put(LISTS[at], list);
        }
    }

    @Inject(method = "copyOverData(Lnet/minecraft/stats/ServerRecipeBook;)V", at = @At("TAIL"), require = 0)
    private void hotwire$carryOver(ServerRecipeBook from, CallbackInfo ci) {
        this.hotwire$carried = ((ServerRecipeBookTagsMixin) (Object) from).hotwire$carried;
    }

    @Unique
    private static List<String> hotwire$read(@Nullable Tag tag) {
        List<String> names = new ArrayList<>();
        if (tag instanceof ListTag list) {
            for (Tag one : list) {
                String text = one.toString();
                names.add(text.length() > 1 && (text.startsWith("\"") || text.startsWith("'"))
                        ? text.substring(1, text.length() - 1) : text);
            }
        }
        return names;
    }
}
*///?} else {
import net.minecraft.stats.ServerRecipeBook;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ServerRecipeBook.class)
public abstract class ServerRecipeBookTagsMixin {
}
//?}
