package dev.moon.hotwire.jvm;

import com.sun.management.DiagnosticCommandMBean;
import com.sun.management.HotSpotDiagnosticMXBean;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WalkCompiles {
    private static final Logger LOGGER = LoggerFactory.getLogger(WalkCompiles.class);
    private static final String OURS = "dev/moon/hotwire/";
    private static final List<String> ONCE = List.of("fabric/registration/CommandRecorder",
            "fabric/registration/ModelReloadCheck", "jar/", "jvm/ClassPathIndex", "rebuild/ConstantPools",
            "redefine/ClassFacts", "redefine/DefinedClasses", "redefine/FieldFacts", "redefine/FieldSites",
            "redefine/GuardUnwrap", "redefine/HandlerGuards", "redefine/HandlerSites", "redefine/OwnMethods",
            "redefine/ReflectionBridge", "redefine/SiteWriter", "registration/FinalReaders",
            "switching/LoadTimeBridge");

    private WalkCompiles() {
    }

    static String findOwnDirectives() {
        return makeDirectives(ONCE.stream().map(OURS::concat).toList());
    }

    private static String makeDirectives(List<String> names) {
        return names.stream().map(name -> "\"" + name + "*.*\"").collect(Collectors.joining(", ", "[{ match: [",
                "], c2: { Exclude: true } }]"));
    }

    public static void keepOwn(Path folder) {
        ask(folder, findOwnDirectives());
    }

    public static void keep(Path folder, List<String> names) {
        ask(folder, makeDirectives(names));
    }

    private static void ask(Path folder, String directives) {
        Thread.ofPlatform().name("hotwire-walk-compiles").daemon().start(() -> {
            try {
                MethodHandles.Lookup trusted = JvmAccess.findTrustedLookup();
                String made = "com.sun.management.internal.";
                Class.forName(made + "PlatformMBeanProviderImpl");
                HotSpotDiagnosticMXBean flags = (HotSpotDiagnosticMXBean) trusted.findConstructor(
                        Class.forName(made + "HotSpotDiagnostic"), MethodType.methodType(void.class)).invoke();
                if (!Boolean.parseBoolean(flags.getVMOption("TieredCompilation").getValue())
                        || flags.getVMOption("CompilationMode").getValue().startsWith("high-only")) {
                    return;
                }
                Files.createDirectories(folder);
                Path file = folder.resolve("compiles-" + System.nanoTime() + ".json").toAbsolutePath();
                try {
                    Files.writeString(file, directives, StandardCharsets.US_ASCII);
                    Path stands = Path.of("").toAbsolutePath();
                    Path named = stands.getRoot().equals(file.getRoot()) ? stands.relativize(file) : file;
                    Class<?> commands = Class.forName(made + "DiagnosticCommandImpl");
                    Object one = trusted.findStatic(commands, "getDiagnosticCommandMBean",
                            MethodType.methodType(DiagnosticCommandMBean.class)).invoke();
                    String said = (String) trusted.findVirtual(commands, "executeDiagnosticCommand",
                            MethodType.methodType(String.class, String.class))
                            .invoke(one, "Compiler.directives_add \"" + named + "\"");
                    LOGGER.info(said.contains("directives added") ? "[Hotwire] left to the quick compiler: {}"
                            : "[Hotwire] the JVM compiles as it would: {}", said.strip());
                } finally {
                    Files.deleteIfExists(file);
                }
            } catch (Throwable e) {
                LOGGER.info("[Hotwire] the JVM compiles as it would: {}", e.toString());
            }
        });
    }
}
