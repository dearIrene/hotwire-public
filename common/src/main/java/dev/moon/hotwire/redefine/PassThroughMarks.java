package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

public final class PassThroughMarks {
    private static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
    private static final byte[] NAMED = "$hotwire$catch".getBytes(StandardCharsets.UTF_8);
    private static final Pattern WRAP = Pattern.compile("[$]hotwire[$]catch(Frame|Tick|Packet)Throw$");

    private PassThroughMarks() {
    }

    public static byte @Nullable [] strip(byte[] bytes) {
        if (!ClassBytes.mentions(bytes, NAMED)) {
            return null;
        }
        ClassNode node = ClassNodes.read(bytes, 0);
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (WRAP.matcher(method.name).find()) {
                boolean seen = take(method.visibleAnnotations);
                changed = take(method.invisibleAnnotations) || seen || changed;
            }
        }
        return changed ? DuckBridge.write(node, 0) : null;
    }

    public static byte @Nullable [] stripLoaded(String internalName, byte[] bytes) {
        for (String mixin : HandlerGuards.getPresentMixins(internalName)) {
            if (mixin.startsWith("dev.moon.hotwire.")) {
                return strip(bytes);
            }
        }
        return null;
    }

    private static boolean take(@Nullable List<AnnotationNode> marks) {
        return marks != null && marks.removeIf(mark -> MERGED.equals(mark.desc));
    }
}
