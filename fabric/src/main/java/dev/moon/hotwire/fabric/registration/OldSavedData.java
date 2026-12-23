package dev.moon.hotwire.fabric.registration;

import dev.moon.hotwire.fabric.mixin.core.world.level.storage.SavedDataStorageAccessor;
import dev.moon.hotwire.fabric.rebuild.GameClasses;
import dev.moon.hotwire.registration.Owners;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
//? if >=26.1 {
import net.minecraft.world.level.storage.SavedDataStorage;
//?} else {
/*import net.minecraft.world.level.storage.DimensionDataStorage;
*///?}
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OldSavedData {
    private static final Logger LOGGER = LoggerFactory.getLogger(OldSavedData.class);

    private OldSavedData() {
    }

    private record Kept(Map<Object, Object> cache, Object key, Object held, SavedData data) {
    }

    public static Runnable takeOut(Set<String> mods) {
        MinecraftServer server = GameClasses.findServer(Minecraft.getInstance());
        if (server == null) {
            return () -> { };
        }
        List<Kept> kept = new ArrayList<>();
        GameHold.onServerAndWait(server, () -> {
            for (ServerLevel level : server.getAllLevels()) {
                takeOut(level.getDataStorage(), mods, kept);
            }
            //? if >=26.1
            takeOut(server.getDataStorage(), mods, kept);
        });
        return kept.isEmpty() ? () -> { } : () -> GameHold.onServerAndWait(server, () -> kept.forEach(one -> {
            one.cache().remove(one.key());
            one.cache().put(one.key(), one.held());
            one.data().setDirty();
        }));
    }

    //? if >=26.1 {
    private static void takeOut(SavedDataStorage storage, Set<String> mods, List<Kept> kept) {
    //?} else {
    /*private static void takeOut(DimensionDataStorage storage, Set<String> mods, List<Kept> kept) {
    *///?}
        Map<Object, Object> cache = ((SavedDataStorageAccessor) storage).hotwire$getCache();
        List<Kept> old = new ArrayList<>();
        cache.forEach((key, held) -> {
            SavedData data = findData(held);
            if (data != null && isOf(data.getClass(), mods)) {
                old.add(new Kept(cache, key, held, data));
            }
        });
        if (old.isEmpty()) {
            return;
        }
        try {
            //? if >=1.21.4 {
            storage.saveAndJoin();
            //?} else {
            /*storage.save();
            *///?}
        } catch (RuntimeException e) {
            LOGGER.info("[Hotwire] what {} saved with the world could not be written before the update", mods, e);
            return;
        }
        old.removeIf(one -> one.data().isDirty());
        old.forEach(one -> cache.remove(one.key()));

        cache.values().removeIf(held -> findData(held) == null);
        kept.addAll(old);
        LOGGER.info("[Hotwire] {} pieces of saved data are read again by the new versions of {}", old.size(), mods);
    }

    private static @Nullable SavedData findData(@Nullable Object held) {
        Object data = held instanceof Optional<?> found ? found.orElse(null) : held;
        return data instanceof SavedData saved ? saved : null;
    }

    private static boolean isOf(Class<?> type, Set<String> mods) {
        String mod = Owners.findModOf(type);
        String shipper = Owners.findShippedBy(type);
        return mod != null ? mods.contains(mod) : shipper != null && mods.contains(shipper);
    }
}
