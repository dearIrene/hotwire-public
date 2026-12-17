package dev.moon.hotwire.jar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.jspecify.annotations.Nullable;

public final class JarWalk {
    private JarWalk() {
    }

    public interface Visitor {
        boolean visit(String name, int depth, Bytes bytes) throws IOException;
    }

    public static final class Bytes {
        private final Reader reader;
        private byte @Nullable [] read;

        private Bytes(Reader reader) {
            this.reader = reader;
        }

        public byte[] read() throws IOException {
            byte[] bytes = this.read;
            if (bytes == null) {
                bytes = this.reader.read();
                this.read = bytes;
            }
            return bytes;
        }
    }

    private interface Reader {
        byte[] read() throws IOException;
    }

    public static boolean walk(Path jar, BiPredicate<String, Integer> nested, ZipBudget budget, Visitor visitor)
            throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
                ZipEntry entry = all.nextElement();
                Bytes bytes = new Bytes(() -> {
                    try (InputStream in = zip.getInputStream(entry)) {
                        return budget.read(in, entry.getSize());
                    }
                });
                if (step(entry.getName(), 0, bytes, nested, budget, visitor)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean step(String name, int depth, Bytes bytes, BiPredicate<String, Integer> nested,
            ZipBudget budget, Visitor visitor) throws IOException {
        return visitor.visit(name, depth, bytes) || (nested.test(name, depth)
                && walkNested(bytes.read(), depth + 1, nested, budget, visitor));
    }

    private static boolean walkNested(byte[] jar, int depth, BiPredicate<String, Integer> nested, ZipBudget budget,
            Visitor visitor) throws IOException {
        ZipBudget.checkDepth(depth);
        ZipBytes zip;
        try {
            zip = new ZipBytes(jar);
        } catch (ZipBytes.Zip64Exception tooLarge) {
            ZipInputStream stream = new ZipInputStream(new ByteArrayInputStream(jar));
            for (ZipEntry entry = stream.getNextEntry(); entry != null; entry = stream.getNextEntry()) {
                long size = entry.getSize();
                if (step(entry.getName(), depth, new Bytes(() -> budget.read(stream, size)), nested, budget,
                        visitor)) {
                    return true;
                }
            }
            return false;
        } catch (ZipException notAJar) {
            return false;
        }
        for (String name : List.copyOf(zip.getNames())) {
            Bytes bytes = new Bytes(() -> {
                byte[] read = zip.read(name, budget);
                return read == null ? new byte[0] : read;
            });
            if (step(name, depth, bytes, nested, budget, visitor)) {
                return true;
            }
        }
        return false;
    }
}
