package dev.moon.hotwire.classfile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

public final class MixinTargets {
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    private MixinTargets() {
    }

    public static byte[] add(byte[] mixin, Collection<String> classes) {
        ClassReader reader = new ClassReader(mixin);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        for (AnnotationNode annotation : node.invisibleAnnotations == null ? List.<AnnotationNode>of()
                : node.invisibleAnnotations) {
            if (annotation.desc.equals(MIXIN)) {
                if (annotation.values == null) {
                    annotation.values = new ArrayList<>();
                }
                int at = annotation.values.indexOf("targets");
                List<Object> names = new ArrayList<>(at < 0 ? List.of() : (List<?>) annotation.values.get(at + 1));
                names.addAll(classes);
                if (at < 0) {
                    annotation.values.add("targets");
                    annotation.values.add(names);
                } else {
                    annotation.values.set(at + 1, names);
                }
            }
        }
        ClassWriter writer = new ClassWriter(reader, 0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
