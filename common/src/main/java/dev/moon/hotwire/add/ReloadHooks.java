package dev.moon.hotwire.add;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ContentScan;
import dev.moon.hotwire.jar.JarWalk;
import dev.moon.hotwire.jar.ZipBudget;
import dev.moon.hotwire.redefine.ClassBytes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

public final class ReloadHooks {
    private static final Set<String> METHODS = Set.of("reload", "method_25931", "prepare", "method_18789", "apply",
            "method_18788", "onResourceManagerReload", "method_14491");
    private static final byte[] INJECTORS = "/injection/Inject;".getBytes(StandardCharsets.UTF_8);

    private ReloadHooks() {
    }

    public static boolean needsModels(Collection<String> grown) {
        return grown.stream().anyMatch(one -> one.startsWith("minecraft:block +") || one.startsWith("minecraft:item +"));
    }

    public static boolean isIn(Path jar, Predicate<String> isListener) {
        try {
            return JarWalk.walk(jar, (name, depth) -> name.endsWith(".jar"), new ZipBudget(),
                    (name, depth, bytes) -> name.endsWith(".class") && ClassBytes.mentions(bytes.read(), INJECTORS)
                            && isHook(bytes.read(), isListener));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isHook(byte[] bytes, Predicate<String> isListener) {
        ClassNode node;
        try {
            node = ClassNodes.read(bytes, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException unreadable) {
            return false;
        }
        return node.methods.stream()
                .flatMap(method -> Stream.of(method.visibleAnnotations, method.invisibleAnnotations))
                .filter(Objects::nonNull).flatMap(List::stream)
                .filter(annotation -> annotation.values != null
                        && annotation.values.indexOf("method") % 2 == 0)
                .map(annotation -> annotation.values.get(annotation.values.indexOf("method") + 1))
                .flatMap(into -> into instanceof List<?> many ? many.stream() : Stream.of(into))
                .anyMatch(into -> METHODS.contains(readName(String.valueOf(into))))
                && Objects.requireNonNullElse(ContentScan.findMixinTargets(node), List.<String>of()).stream()
                        .anyMatch(target -> isListener.test(target.replace('/', '.')));
    }

    private static String readName(String target) {
        String name = target.split("\\(", 2)[0];
        return name.substring(name.lastIndexOf(';') + 1);
    }
}
