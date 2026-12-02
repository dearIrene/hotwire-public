package dev.moon.hotwire.fabric;

import dev.moon.hotwire.redefine.Tripwire;
import java.util.List;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;

final class OffPacks {
    private OffPacks() {
    }

    static ResourceManager leaveOut(ResourceManager resources) {
        List<PackResources> all = resources.listPacks().toList();
        List<PackResources> left = all.stream().filter(pack -> !Tripwire.isOfOffMod(pack.getClass())).toList();
        return left.size() == all.size() ? resources : new MultiPackResourceManager(PackType.CLIENT_RESOURCES, left);
    }
}
