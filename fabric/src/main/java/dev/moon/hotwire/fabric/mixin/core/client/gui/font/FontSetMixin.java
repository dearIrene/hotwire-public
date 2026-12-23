package dev.moon.hotwire.fabric.mixin.core.client.gui.font;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.font.GlyphProvider;
import dev.moon.hotwire.concurrent.LazyList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FontSet.class)
public abstract class FontSetMixin {
    @WrapOperation(method = "reload(Ljava/util/Set;)V", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/font/FontSet;selectProviders(Ljava/util/List;Ljava/util/Set;)"
                    + "Ljava/util/List;"))
    private List<GlyphProvider> hotwire$selectAtFirstText(FontSet font, List<GlyphProvider.Conditional> all,
            Set<FontOption> options, Operation<List<GlyphProvider>> select) {
        return new LazyList<>(() -> select.call(font, all, options));
    }
}
