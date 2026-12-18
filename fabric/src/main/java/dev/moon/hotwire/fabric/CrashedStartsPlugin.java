package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.report.CrashedStarts;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class CrashedStartsPlugin implements IMixinConfigPlugin {
    private static volatile boolean off;

    @Override
    public void onLoad(String mixinPackage) {
        try {
            FabricLoader loader = FabricLoader.getInstance();

            if (!LaunchSupport.isFabricOwn()
                    || (loader.isModLoaded("hotwire-harness") && !Flags.CRASHED_STARTS_TEST)) {
                return;
            }
            Path game = loader.getGameDir();
            String version = loader.getModContainer("hotwire")
                    .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
            off = CrashedStarts.decide(game, game.resolve("hotwire"), version);
        } catch (RuntimeException | LinkageError e) {
            off = false;
        }
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !off;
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
