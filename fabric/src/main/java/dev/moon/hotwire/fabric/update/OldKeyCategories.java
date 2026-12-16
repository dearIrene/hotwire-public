package dev.moon.hotwire.fabric.update;

import dev.moon.hotwire.redefine.ArrivingClasses;
import java.util.Collection;
import net.minecraft.client.KeyMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OldKeyCategories {
    private static final Logger LOGGER = LoggerFactory.getLogger(OldKeyCategories.class);

    private static final String COPIES = "hotwire_live.";

    private OldKeyCategories() {
    }

    public static boolean isOwn(Object category, Collection<KeyMapping> running) {
        boolean copy = StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> frame.getClassName().startsWith(COPIES)));
        if (!copy && (!ArrivingClasses.isStarting()
                || running.stream().anyMatch(key -> category.equals(key.getCategory())))) {
            return false;
        }
        LOGGER.info("[Hotwire] the key category {} the game has already is the arriving mod's own, {}", category,
                copy ? "its old version's" : "left by an earlier add");
        return true;
    }
}
