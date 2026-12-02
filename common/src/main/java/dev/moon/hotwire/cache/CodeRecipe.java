package dev.moon.hotwire.cache;

import dev.moon.hotwire.jar.ZipBytes;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.Collections;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

public final class CodeRecipe {
    private CodeRecipe() {
    }

    public static byte @Nullable [] find(String label, Predicate<String> classes) {
        CacheKey.Builder recipe = CacheKey.of(label);
        boolean any = false;
        try {
            CodeSource source = CodeRecipe.class.getProtectionDomain().getCodeSource();
            Path own = source == null ? null : Path.of(source.getLocation().toURI());
            if (own == null || !Files.isRegularFile(own)) {
                return null;
            }

            try (ZipFile zip = new ZipFile(own.toFile())) {
                for (ZipEntry entry : Collections.list(zip.entries())) {
                    if (classes.test(entry.getName()) && entry.getName().endsWith(".class")) {
                        ClassWriter bare = new ClassWriter(0);
                        try (InputStream in = zip.getInputStream(entry)) {
                            new ClassReader(ZipBytes.readEntry(in)).accept(bare, ClassReader.SKIP_DEBUG);
                        }
                        recipe.add(entry.getName()).add(bare.toByteArray());
                        any = true;
                    }
                }
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            return null;
        }
        if (!any) {
            return null;
        }
        CacheKey made = recipe.build();
        return (Long.toHexString(made.high()) + Long.toHexString(made.low())).getBytes(StandardCharsets.UTF_8);
    }
}
