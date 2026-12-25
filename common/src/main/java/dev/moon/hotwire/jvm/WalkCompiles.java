package dev.moon.hotwire.jvm;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import javax.management.JMException;
import javax.management.ObjectName;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WalkCompiles {
    private static final Logger LOGGER = LoggerFactory.getLogger(WalkCompiles.class);
    private static final List<String> WALK = List.of("registration/CollectionReferences",
            "registration/ElementOwners", "registration/ElementTakes", "registration/Fields",
            "registration/FieldReferences", "registration/Wrappers", "registration/FastutilArrays",
            "registration/LoadedCheckAnswers", "registration/MergedMembers", "registration/LookRoots",
            "registration/ReflectedOwners", "registration/Lambdas", "registration/HandedSearch",
            "redefine/ClassFacts", "redefine/FieldSlots",
            "redefine/FieldFacts", "registration/ModSearch", "registration/SearchRows", "registration/RowFacts",
            "registration/ContainerArrays", "registration/CollectionParts", "registration/Marks",
            "registration/ClassIndex", "registration/ValueOwners", "registration/FixedLists");

    private WalkCompiles() {
    }

    static String findDirective() {
        return WALK.stream().map(name -> "\"dev/moon/hotwire/" + name + "*.*\"")
                .collect(Collectors.joining(", ", "[{ match: [", "], c2: { Exclude: true } }]"));
    }

    public static void keepToQuickCompiler() {
        Thread.ofPlatform().name("hotwire-walk-compiles").daemon().start(() -> {
            try {
                Path file = Files.createTempFile("hotwire-walk", ".json");
                try {
                    Files.writeString(file, findDirective());
                    Object said = ManagementFactory.getPlatformMBeanServer().invoke(
                            new ObjectName("com.sun.management:type=DiagnosticCommand"), "compilerDirectivesAdd",
                            new Object[] {new String[] {file.toString()}}, new String[] {String[].class.getName()});
                    LOGGER.info("[Hotwire] an off's search is left to the quick compiler: {}",
                            String.valueOf(said).trim());
                } finally {
                    Files.deleteIfExists(file);
                }
            } catch (IOException | JMException | RuntimeException e) {
                LOGGER.info("[Hotwire] an off's search keeps the JVM's own compiling: {}", e.toString());
            }
        });
    }
}
