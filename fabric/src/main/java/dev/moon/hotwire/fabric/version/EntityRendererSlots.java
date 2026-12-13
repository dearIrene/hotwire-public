package dev.moon.hotwire.fabric.version;

import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
//? if >=26.4 {
/*import dev.moon.hotwire.fabric.mixin.core.core.HolderReferenceAccessor;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.core.Holder;
*///?} else {
import dev.moon.hotwire.fabric.mixin.core.client.renderer.entity.EntityRenderersAccessor;
import net.minecraft.world.entity.EntityType;
//?}

public final class EntityRendererSlots {
    private EntityRendererSlots() {
    }

    public static Map<Object, EntityRendererProvider<?>> read() {
        Map<Object, EntityRendererProvider<?>> slots = new LinkedHashMap<>();
        //? if >=26.4 {
        /*BuiltInClientRegistries.ENTITY_RENDERER.listElements().forEach(holder -> slots.put(holder, holder.value()));
        *///?} else {
        slots.putAll(EntityRenderersAccessor.hotwire$getProviders());
        //?}
        return slots;
    }

    public static void write(Object slot, EntityRendererProvider<?> provider) {
        //? if >=26.4 {
        /*((HolderReferenceAccessor) (Holder.Reference<?>) slot).hotwire$setValue(provider);
        *///?} else {
        EntityRenderersAccessor.hotwire$getProviders().put((EntityType<?>) slot, provider);
        //?}
    }
}
