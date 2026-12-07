package dev.moon.hotwire.fabric.mixin.core.core;

import net.minecraft.core.Holder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Holder.Reference.class)
public interface HolderReferenceAccessor {
    @Accessor("value")
    void hotwire$setValue(Object value);
}
