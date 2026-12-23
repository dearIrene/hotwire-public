package dev.moon.hotwire.fabric.mixin.core.server.packs;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.moon.hotwire.jar.ZipListings;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(FilePackResources.class)
public abstract class FilePackResourcesMixin {
    @Shadow
    private String addPrefix(String path) {
        throw new AssertionError();
    }

    @WrapOperation(method = "listResources", require = 0, at = @At(value = "INVOKE",
            target = "Ljava/util/zip/ZipFile;entries()Ljava/util/Enumeration;"))
    private Enumeration<? extends ZipEntry> hotwire$listNamespace(ZipFile zip,
            Operation<Enumeration<? extends ZipEntry>> entries, PackType type, String namespace, String path,
            PackResources.ResourceOutput output) {
        return ZipListings.list(zip, this.addPrefix(type.getDirectory() + "/" + namespace + "/"));
    }
}
