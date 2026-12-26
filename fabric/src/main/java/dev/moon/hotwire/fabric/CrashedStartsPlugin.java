package dev.moon.hotwire.fabric;

import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.engine.CacheLimit;
import dev.moon.hotwire.engine.ModsFolder;
import dev.moon.hotwire.report.CrashedStarts;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class CrashedStartsPlugin implements IMixinConfigPlugin {
    @Override
    public void onLoad(String mixinPackage) {
        decideNow();
    }

    static boolean decideNow() {
        try {
            FabricLoader loader = FabricLoader.getInstance();

            if (!LaunchSupport.isFabricOwn()
                    || (loader.isModLoaded("hotwire-harness") && !Flags.CRASHED_STARTS_TEST)) {
                return false;
            }
            Path game = loader.getGameDir();
            String version = loader.getModContainer("hotwire")
                    .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
            CrashedStarts.setLoadedCheck(name -> FabricLauncherBase.getLauncher().isClassLoaded(name));
            boolean off = CrashedStarts.decide(game, game.resolve("hotwire"), ModsFolder.find(loader), version,
                    CacheLimit::findCacheFolder);

                CrashedStarts.watchEarlyEnd(frame -> frame.getClassName().startsWith("net.fabricmc.loader.impl.")
                        && (frame.getMethodName().equals("handleFormattedException")
                    || frame.getMethodName().equals("displayError")));
            return off;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return LaunchSupport.isFabricOwn() && !decideNow();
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
