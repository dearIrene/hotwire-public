package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.redefine.FieldSlots;
import dev.moon.hotwire.registration.Fields;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.Owners;
import dev.moon.hotwire.registration.RegistrationJournal;
import dev.moon.hotwire.seam.Games;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OptionSwaps {
    private static final Logger LOGGER = LoggerFactory.getLogger(OptionSwaps.class);

    private static final Map<String, List<Swap>> SWAPS = new ConcurrentHashMap<>();

    private record Swap(FieldSlots.Slot field, OptionInstance<?> game, OptionInstance<?> theirs) {
        @SuppressWarnings("ReferenceEquality")
        boolean put(OptionInstance<?> going, OptionInstance<?> coming) {
            Object options = Minecraft.getInstance().options;
            try {
                if (this.field.get(options) != going) {
                    return false;
                }
                this.field.set(options, coming);
                return true;
            } catch (IllegalAccessException e) {
                LOGGER.warn("[Hotwire] the option {} could not be put back", this.field.getName(), e);
                return false;
            }
        }
    }

    private record SwapTake(String mod, Swap swap, Object given) implements RegistrationJournal.Take {
        @Override
        public void restore() {
            if (this.swap.put(this.swap.game(), this.swap.theirs())
                    && !Objects.equals(this.given, this.swap.game().get())) {
                carry(this.swap.game(), this.swap.theirs());
            }
        }

        @Override
        public String describe() {
            return "the option " + this.swap.field().getName() + " of " + this.mod;
        }

        @Override
        public RegistrationJournal.Where getWhere() {
            return RegistrationJournal.Where.GAME_BEFORE_FRAME;
        }
    }

    private OptionSwaps() {
    }

    @SuppressWarnings("ReferenceEquality")
    public static Runnable watch(Collection<String> ids) {
        Map<FieldSlots.Slot, OptionInstance<?>> before = read();
        return () -> read().forEach((field, now) -> {
            OptionInstance<?> was = before.get(field);
            if (was == null || was == now) {
                return;
            }
            carry(was, now);
            String owner = findOwner(ids, now);
            if (owner != null) {
                SWAPS.computeIfAbsent(owner, any -> new ArrayList<>()).add(new Swap(field, was, now));
            }
            LOGGER.info("[Hotwire] the option {} is {}'s now, with the player's value", field.getName(),
                    owner == null ? ids : owner);
        });
    }

    public static void takeOut(Collection<String> mods) {
        if (mods.stream().noneMatch(SWAPS::containsKey)) {
            return;
        }
        Games.getNow().runBeforeFrameAndWait(() -> {
            for (String mod : mods) {
                for (Swap swap : SWAPS.getOrDefault(mod, List.of())) {
                    if (swap.put(swap.theirs(), swap.game())) {
                        carry(swap.theirs(), swap.game());
                        GameRegistrations.getJournal().addTake(mod, new SwapTake(mod, swap, swap.game().get()));
                    }
                }
            }
        }, "options put back");
    }

    private static Map<FieldSlots.Slot, OptionInstance<?>> read() {
        Map<FieldSlots.Slot, OptionInstance<?>> found = new LinkedHashMap<>();
        Object options = Minecraft.getInstance().options;
        for (FieldSlots.Slot field : Fields.getDeclared(Options.class)) {
            try {
                if (!field.isStatic() && field.get(options) instanceof OptionInstance<?> option) {
                    found.put(field, option);
                }
            } catch (IllegalAccessException e) {
                LOGGER.debug("[Hotwire] the option {} could not be read: {}", field.getName(), e.toString());
            }
        }
        return found;
    }

    private static @Nullable String findOwner(Collection<String> ids, OptionInstance<?> option) {
        if (ids.size() == 1) {
            return ids.iterator().next();
        }
        String owner = Owners.findModOf(((Object) option.values()).getClass());
        return owner != null && ids.contains(owner) ? owner : null;
    }

    @SuppressWarnings("unchecked")
    private static void carry(OptionInstance<?> from, OptionInstance<?> to) {
        try {
            ((OptionInstance<Object>) to).set(from.get());
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] an option keeps its own value, as the one before it was of another kind: {}",
                    e.toString());
        }
    }
}
