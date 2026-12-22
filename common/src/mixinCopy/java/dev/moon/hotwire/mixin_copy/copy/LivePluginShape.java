package dev.moon.hotwire.mixin_copy.copy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class LivePluginShape implements IMixinConfigPlugin {
    static final String DECLINED = "hotwireDeclined";
    private static final String DECIDES = "hotwireDecides";
    private @Nullable Object live;
    private Set<String> declined = Set.of();

    @Override
    public void onLoad(String mixinPackage) {
        String own = CopyMixinService.takeShapeConfig();
        byte[] config = own != null ? CopyMixinService.findConfig(own) : CopyMixinService.findConfigOf(mixinPackage);
        String text = config == null ? "" : new String(config, StandardCharsets.UTF_8);
        this.declined = Set.copyOf(RetainedPluginShape.readList(text, DECLINED));
        this.live = text.contains("\"" + DECIDES + "\"") ? null
                : CopyMixinService.findLivePlugin(own != null ? own : mixinPackage);
    }

    @Override
    public @Nullable String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return !this.declined.contains(mixinClassName + ' ' + targetClassName);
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
        Object plugin = this.live;
        if (plugin != null) {
            CopyMixinService.transformLive(plugin, targetClassName, targetClass, mixinClassName);
        }
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName,
            IMixinInfo mixinInfo) {
    }
}
