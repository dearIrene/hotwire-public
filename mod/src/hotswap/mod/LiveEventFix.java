package hotswap.mod;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

import hotswap.agent.HotswapAgent;

/**
 * Forge rewrites every mod's Event subclasses when it loads them (adding the listener list the
 * event bus needs). Live-loaded classes skip that step, so their events cannot be posted.
 * This rewrites the copy of the jar with Forge's own transformer before the module is built.
 */
final class LiveEventFix {

    private LiveEventFix() {
    }

    /** Rewrites the classes of the jar in place. Returns how many classes were changed. */
    static int rewriteJar(Path jar, ClassLoader loader) throws Exception {
        Object transformer = Class.forName("net.minecraftforge.eventbus.EventSubclassTransformer", true, loader)
                .getConstructor().newInstance();
        Method transform = transformer.getClass().getMethod("transform", ClassNode.class, Type.class);

        Path tmp = jar.resolveSibling(jar.getFileName().toString() + ".rewritten");
        int changed = 0;
        try (ZipFile in = new ZipFile(jar.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(tmp))) {
            Enumeration<? extends ZipEntry> entries = in.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                byte[] data = readAll(in.getInputStream(entry));
                String name = entry.getName();
                if (name.endsWith(".class") && !name.endsWith("module-info.class")) {
                    byte[] rewritten = rewriteClass(data, transformer, transform);
                    if (rewritten != null) {
                        data = rewritten;
                        changed++;
                    }
                }
                out.putNextEntry(new ZipEntry(name));
                out.write(data);
                out.closeEntry();
            }
        }
        Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING);
        HotswapAgent.log("Live events: rewrote " + changed + " class(es) in " + jar.getFileName() + ".");
        return changed;
    }

    /** Returns the rewritten class bytes, or null when the class needs no change. */
    private static byte[] rewriteClass(byte[] data, Object transformer, Method transform) throws Exception {
        ClassReader reader = new ClassReader(data);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        @SuppressWarnings("unchecked")
        Optional<ClassNode> result = (Optional<ClassNode>) transform.invoke(transformer, node, Type.getObjectType(node.name));
        if (!result.isPresent()) {
            return null;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        result.get().accept(writer);
        return writer.toByteArray();
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream stream = in) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = stream.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
            }
            return buffer.toByteArray();
        }
    }
}
