package dev.moon.hotwire.fabric;

import com.mojang.blaze3d.audio.Channel;
import com.mojang.blaze3d.audio.Library;
import com.mojang.blaze3d.audio.Listener;
import dev.moon.hotwire.fabric.registration.GameHold;
import java.util.Collection;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SoundRestart {
    private static final Logger LOGGER = LoggerFactory.getLogger(SoundRestart.class);

    private static final Set<String> SYSTEM = Stream.of(SoundEngine.class, SoundManager.class, Library.class,
            Channel.class, Listener.class).map(Type::getInternalName).collect(Collectors.toUnmodifiableSet());

    private static volatile Function<Collection<String>, Set<String>> changedBy = ids -> Set.of();

    private SoundRestart() {
    }

    public static void findChangedWith(Function<Collection<String>, Set<String>> lookup) {
        changedBy = lookup;
    }

    @SuppressWarnings("FutureReturnValueIgnored")
    public static void restartIfChangedBy(Collection<String> mods) {
        boolean changed = changedBy.apply(mods).stream().anyMatch(name -> {
            int nest = name.indexOf('$');
            return SYSTEM.contains(nest < 0 ? name : name.substring(0, nest));
        });
        if (!changed) {
            return;
        }
        Minecraft game = Minecraft.getInstance();
        GameHold.onGameBeforeNextFrame(() -> {
            LOGGER.info("[Hotwire] the sound system starts again for the hooks of {} in it", mods);
            game.getSoundManager().reload();
        }, game);
    }
}
