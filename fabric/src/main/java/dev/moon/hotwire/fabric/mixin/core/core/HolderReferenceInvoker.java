package dev.moon.hotwire.fabric.mixin.core.core;

import java.util.Collection;
import net.minecraft.core.Holder;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Holder.Reference.class)
public interface HolderReferenceInvoker<T> {
    @Invoker("bindTags")
    void hotwire$bindTags(Collection<TagKey<T>> tags);
}
