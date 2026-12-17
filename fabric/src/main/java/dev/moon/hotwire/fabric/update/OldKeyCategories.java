package dev.moon.hotwire.fabric.update;

import dev.moon.hotwire.redefine.ArrivingClasses;
import dev.moon.hotwire.redefine.FieldHolders;
import java.util.Collection;
import net.minecraft.client.KeyMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OldKeyCategories {
    private static final Logger LOGGER = LoggerFactory.getLogger(OldKeyCategories.class);

    private static final String COPIES = "hotwire_live.";

    private static final String SET_UP_AGAIN = FieldHolders.class.getName();

    private OldKeyCategories() {
    }

    public static boolean isOwn(Object category, Collection<KeyMapping> running) {
        String again = StackWalker.getInstance().walk(frames -> frames.map(StackWalker.StackFrame::getClassName)
                .filter(name -> name.startsWith(COPIES) || name.equals(SET_UP_AGAIN)).findFirst().orElse(null));
        if (again == null && (!ArrivingClasses.isStarting()
                || running.stream().anyMatch(key -> category.equals(key.getCategory())))) {
            return false;
        }
        LOGGER.info("[Hotwire] the key category {} the game has already is the arriving mod's own, {}", category,
                again == null ? "left by an earlier add" : again.startsWith(COPIES) ? "its old version's"
                        : "set up again by its class's rebuild");
        return true;
    }
}
