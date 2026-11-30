package dev.moon.hotwire.engine;

import dev.moon.hotwire.report.StartTimes;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BytecodeLibrary {
    private static final Logger LOGGER = LoggerFactory.getLogger(BytecodeLibrary.class);
    private static final String PACKAGE = "org/objectweb/asm/";

    private BytecodeLibrary() {
    }

    public static void loadWhole() {
        long began = System.nanoTime();
        ClassLoader loader = BytecodeLibrary.class.getClassLoader();
        Set<Path> jars = new HashSet<>();
        int loaded = 0;
        for (Class<?> part : List.of(ClassReader.class, ClassNode.class, ClassRemapper.class, Analyzer.class)) {
            try {
                CodeSource source = part.getProtectionDomain().getCodeSource();
                Path jar = source == null || source.getLocation() == null ? null
                        : Path.of(source.getLocation().toURI());
                if (jar != null && Files.isRegularFile(jar) && jars.add(jar)) {
                    loaded += loadEach(jar, loader);
                }
            } catch (IOException | URISyntaxException | RuntimeException e) {
                LOGGER.debug("[Hotwire] the bytecode library's {} was not loaded ahead: {}", part.getName(),
                        e.toString());
            }
        }
        LOGGER.debug("[Hotwire] {} classes of the bytecode library loaded ahead", loaded);
        StartTimes.add("load the bytecode library ahead", began);
    }

    static int loadEach(Path jar, ClassLoader loader) throws IOException {
        int loaded = 0;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry entry : zip.stream().toList()) {
                String name = entry.getName();
                if (!name.startsWith(PACKAGE) || !name.endsWith(".class")) {
                    continue;
                }
                try {
                    Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false, loader);
                    loaded++;
                } catch (ClassNotFoundException | LinkageError e) {
                }
            }
        }
        return loaded;
    }
}
