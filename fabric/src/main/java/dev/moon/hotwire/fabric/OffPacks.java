package dev.moon.hotwire.fabric;

import dev.moon.hotwire.add.LoaderModList;
import dev.moon.hotwire.redefine.Tripwire;
import java.util.List;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class OffPacks {
    private static final Logger LOGGER = LoggerFactory.getLogger(OffPacks.class);

    private OffPacks() {
    }

    static ResourceManager leaveOut(ResourceManager resources) {
        List<PackResources> all = resources.listPacks().toList();
        List<PackResources> left = all.stream().filter(pack -> !Tripwire.isOfOffMod(pack.getClass())).toList();
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Hotwire] reads after the switch leave out {} of {} packs; the packs' classes: {}",
                    all.size() - left.size(), all.size(), all.stream().map(pack -> pack.getClass().getName())
                            .distinct().toList());
        }

        return left.size() == all.size() && LoaderModList.getHidden().isEmpty() ? resources
                : new MultiPackResourceManager(PackType.CLIENT_RESOURCES, left);
    }
}
