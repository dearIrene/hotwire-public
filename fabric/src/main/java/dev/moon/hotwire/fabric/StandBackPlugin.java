package dev.moon.hotwire.fabric;

import dev.moon.hotwire.report.StandBack;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class StandBackPlugin implements IMixinConfigPlugin {
    private static volatile boolean inert;

    @Override
    public void onLoad(String mixinPackage) {
        try {
            FabricLoader loader = FabricLoader.getInstance();

            if (!LaunchSupport.isFabricOwn()
                    || (loader.isModLoaded("hotwire-harness") && !"test".equals(System.getProperty("hotwire.standback")))) {
                return;
            }
            Path game = loader.getGameDir();
            String version = loader.getModContainer("hotwire")
                    .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
            inert = StandBack.decide(game, game.resolve("hotwire"), version);
        } catch (RuntimeException | LinkageError e) {
            inert = false;
        }
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !inert;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public @Nullable List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName,
            IMixinInfo mixinInfo) {
    }
}
