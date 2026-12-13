package dev.moon.hotwire.fabric.mixin.core.client.renderer;

//? if >=26.2 {
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(StagedVertexBuffer.class)
public interface StagedVertexBufferAccessor {
    @Accessor("stagingBuffer")
    ByteBufferBuilder hotwire$getStagingBuffer();

    @Accessor("lastVertexBuilder")
    void hotwire$setLastVertexBuilder(BufferBuilder builder);

    @Accessor("lastBuildingDraw")
    void hotwire$setLastBuildingDraw(StagedVertexBuffer.Draw draw);

    @Mixin(GuiRenderer.class)
    interface Gui {
        @Accessor("vertexBuffer")
        StagedVertexBuffer hotwire$getVertexBuffer();
    }
}
//?} else {
/*import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
public interface StagedVertexBufferAccessor {
    @Mixin(Minecraft.class)
    interface Gui {
    }
}
*///?}
