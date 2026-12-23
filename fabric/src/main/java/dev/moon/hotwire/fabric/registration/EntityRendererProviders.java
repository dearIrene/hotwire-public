package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.version.EntityRendererSlots;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.RegistrationJournal;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.minecraft.world.entity.Entity;

public final class EntityRendererProviders {
    private static final EntityRendererProvider<Entity> NOTHING = NoopRenderer::new;
    private final AtomicBoolean changed = new AtomicBoolean();

    private record Removal(EntityRendererProviders from, Object slot, EntityRendererProvider<?> provider)
            implements RegistrationJournal.Take {
        @Override
        @SuppressWarnings("ReferenceEquality")
        public void restore() {
            if (EntityRendererSlots.read().get(this.slot) == NOTHING) {
                EntityRendererSlots.write(this.slot, this.provider);
                this.from.changed.set(true);
            }
        }

        @Override
        public String describe() {
            return "the renderer of " + this.slot;
        }
    }

    public void takeOut(Collection<String> mods) {
        boolean any = false;
        for (Map.Entry<Object, EntityRendererProvider<?>> slot : EntityRendererSlots.read().entrySet()) {
            EntityRendererProvider<?> provider = slot.getValue();
            String mod = provider == null ? null : Owners.findModOf(provider.getClass());
            if (provider != null && mod != null && mods.contains(mod)) {
                GameRegistrations.getJournal().addTake(mod, new Removal(this, slot.getKey(), provider));
                EntityRendererSlots.write(slot.getKey(), NOTHING);
                any = true;
            }
        }
        if (any) {
            this.changed.set(true);
        }
    }

    public static Set<String> findMakers(Collection<String> mods) {
        Set<String> makers = new HashSet<>();
        for (EntityRendererProvider<?> provider : EntityRendererSlots.read().values()) {
            String mod = provider == null ? null : Owners.findModOf(provider.getClass());
            if (mod != null && mods.contains(mod)) {
                makers.add(mod);
            }
        }
        return makers;
    }

    public boolean takeChanged() {
        return this.changed.getAndSet(false);
    }
}
