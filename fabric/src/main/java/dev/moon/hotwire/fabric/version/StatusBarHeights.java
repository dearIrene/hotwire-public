package dev.moon.hotwire.fabric.version;

//? if >=1.21.6 {
import dev.moon.hotwire.registration.CallerOwner;
import dev.moon.hotwire.registration.GameRegistrations;
import dev.moon.hotwire.registration.RecorderSupport;
import dev.moon.hotwire.registration.Registration;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.rendering.v1.hud.StatusBarHeightProvider;
import net.minecraft.world.entity.player.Player;
//?}

public final class StatusBarHeights {
    private StatusBarHeights() {
    }

    //? if >=1.21.6 {
    public static StatusBarHeightProvider wrap(Object id, StatusBarHeightProvider provider) {
        CallerOwner.Owner owner = provider instanceof Height ? null : RecorderSupport.findOwner();
        if (owner == null) {
            return provider;
        }
        Height height = new Height(id, provider);
        GameRegistrations.getJournal().record(owner.mod(), height);
        return height;
    }

    public static Function<StatusBarHeightProvider, StatusBarHeightProvider> wrapReplacer(Object id,
            Function<StatusBarHeightProvider, StatusBarHeightProvider> replacer) {
        CallerOwner.Owner owner = replacer instanceof Replacement ? null : RecorderSupport.findOwner();
        if (owner == null) {
            return replacer;
        }
        Replacement replacement = new Replacement(id, replacer);
        GameRegistrations.getJournal().record(owner.mod(), replacement);
        return replacement;
    }

    private static final class Height implements Registration, StatusBarHeightProvider {
        private final Object id;
        private final StatusBarHeightProvider provider;
        private volatile boolean isActive = true;

        Height(Object id, StatusBarHeightProvider provider) {
            this.id = id;
            this.provider = provider;
        }

        @Override
        public int getStatusBarHeight(Player player) {
            return this.isActive ? this.provider.getStatusBarHeight(player) : 0;
        }

        @Override
        public String getKind() {
            return "status bar height";
        }

        @Override
        public String describe() {
            return this.id.toString();
        }

        @Override
        public void remove() {
            this.isActive = false;
        }

        @Override
        public void restore() {
            this.isActive = true;
        }
    }

    private static final class Replacement implements Registration,
            Function<StatusBarHeightProvider, StatusBarHeightProvider> {
        private final Object id;
        private final Function<StatusBarHeightProvider, StatusBarHeightProvider> replacer;
        private volatile boolean isActive = true;

        Replacement(Object id, Function<StatusBarHeightProvider, StatusBarHeightProvider> replacer) {
            this.id = id;
            this.replacer = replacer;
        }

        @Override
        public StatusBarHeightProvider apply(StatusBarHeightProvider replaced) {
            return new Chosen(this, this.replacer.apply(replaced), replaced);
        }

        @Override
        public String getKind() {
            return "status bar height replacement";
        }

        @Override
        public String describe() {
            return this.id.toString();
        }

        @Override
        public void remove() {
            this.isActive = false;
        }

        @Override
        public void restore() {
            this.isActive = true;
        }
    }

    private record Chosen(Replacement of, StatusBarHeightProvider mods, StatusBarHeightProvider replaced)
            implements StatusBarHeightProvider {
        @Override
        public int getStatusBarHeight(Player player) {
            return this.of.isActive ? this.mods.getStatusBarHeight(player) : this.replaced.getStatusBarHeight(player);
        }
    }
    //?}
}
