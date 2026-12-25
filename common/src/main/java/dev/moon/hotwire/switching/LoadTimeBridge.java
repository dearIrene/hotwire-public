package dev.moon.hotwire.switching;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.redefine.AccessBridge;
import dev.moon.hotwire.redefine.Adoption;
import dev.moon.hotwire.redefine.DuckBridge;
import dev.moon.hotwire.redefine.FieldHolders;
import dev.moon.hotwire.redefine.HandlerGuards;
import dev.moon.hotwire.redefine.HotwireLoaders;
import dev.moon.hotwire.redefine.Linker;
import dev.moon.hotwire.redefine.OldClasses;
import dev.moon.hotwire.redefine.PassThroughMarks;
import dev.moon.hotwire.redefine.ReflectionBridge;
import dev.moon.hotwire.redefine.Relocations;
import dev.moon.hotwire.redefine.ShutOverrides;
import dev.moon.hotwire.redefine.TripwireSites;
import dev.moon.hotwire.report.StartTimes;
import java.io.IOException;
import java.lang.instrument.ClassFileTransformer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LoadTimeBridge implements ClassFileTransformer {
    private static final Logger LOGGER = LoggerFactory.getLogger(LoadTimeBridge.class);

    private final Predicate<String> differs;
    private final BiFunction<String, byte[], byte @Nullable []> mix;
    private final BiFunction<String, byte[], byte @Nullable []> mixWithoutOff;
    private final Predicate<String> stuckForOff;
    private final DefinitionWatcher defined;
    private final Supplier<Set<String>> adopted;
    private final Relocations relocations;

    private final HotwireLoaders loaders = new HotwireLoaders();

    interface DefinitionWatcher {
        void accept(String name, byte[] bytes, @Nullable ClassLoader loader, @Nullable ClassLoader inGame);
    }

    private static final ThreadLocal<Set<String>> MIXING = ThreadLocal.withInitial(HashSet::new);

    LoadTimeBridge(Predicate<String> differs, BiFunction<String, byte[], byte @Nullable []> mix,
            BiFunction<String, byte[], byte @Nullable []> mixWithoutOff, Predicate<String> stuckForOff,
            DefinitionWatcher defined, Supplier<Set<String>> adopted, Relocations relocations) {
        this.differs = differs;
        this.mix = mix;
        this.mixWithoutOff = mixWithoutOff;
        this.stuckForOff = stuckForOff;
        this.defined = defined;
        this.adopted = adopted;
        this.relocations = relocations;
    }

    @Override
    public byte @Nullable [] transform(@Nullable ClassLoader loader, @Nullable String className,
            @Nullable Class<?> redefining, @Nullable ProtectionDomain domain, byte[] bytes) {
        if (className == null) {
            return null;
        }
        if (redefining != null) {
            return PassThroughMarks.strip(bytes);
        }
        if (bytes.length == 0) {
            LOGGER.info("[Hotwire] {} was given to the JVM with no bytes in it", className);
            return null;
        }
        if (!MIXING.get().add(className)) {
            LOGGER.error("[Hotwire] {} was asked for while it was being mixed", className,
                    new IllegalStateException(className));
            return null;
        }
        long began = System.nanoTime();
        try {
            byte[] made = this.bridge(loader, className, domain, bytes);
            this.defined.accept(className, made == null ? bytes : made, loader,
                    loader != null && this.loaders.seesHotwire(loader) ? loader : null);
            byte[] unmarked = made == null ? null : PassThroughMarks.stripLoaded(className, made);
            return unmarked == null ? made : unmarked;
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("[Hotwire] {} loaded as the game made it, with the game's own mix and no bridge to what"
                    + " switches added", className, e);
            return null;
        } finally {
            MIXING.get().remove(className);
            StartTimes.add(StartTimes.LOAD_TIME_MIXER, began);
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private byte @Nullable [] bridge(@Nullable ClassLoader loader, String className, @Nullable ProtectionDomain domain,
            byte[] bytes) {
        byte[] mixed = loader == LoadTimeMixer.GAME && this.differs.test(className) ? this.mix.apply(className, bytes)
                : null;

        byte[] base = this.relocations.remap(mixed == null ? bytes : mixed);
        if (base != bytes) {
            mixed = base;
        }
        if (!this.loaders.seesHotwire(loader) || isHotwireItself(className, domain)
                || AccessBridge.isAccessor(className) || isJdkProxy(className, bytes)) {
            return mixed;
        }

        byte[] reaching = FieldHolders.reachAdded(base);
        if (reaching != base) {
            base = reaching;
            mixed = reaching;
        }
        byte[] guarded = HandlerGuards.ENABLED ? HandlerGuards.rewrite(className, base) : null;
        if (guarded != null && mixed != null && this.stuckForOff.test(className)) {
            mixed = this.mixWithoutOff.apply(className, bytes);
            base = this.relocations.remap(mixed == null ? bytes : mixed);
            guarded = HandlerGuards.rewrite(className, base);
        }
        if (guarded != null) {
            base = guarded;
            mixed = guarded;
        }
        String mod = HandlerGuards.ENABLED && TripwireSites.isArmedAtLoad() ? TripwireSites.findModOfClass(className)
                : null;
        byte[] armed = null;
        try {
            armed = mod == null ? null : TripwireSites.arm(className, base, mod);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            LOGGER.debug("[Hotwire] {} loads without its mod's flag: {}", className, e.toString());
        }
        if (armed != null) {
            base = armed;
            mixed = armed;
        }

        byte[] bridged = Adoption.rewrite(AccessBridge.eraseCallSites(ReflectionBridge.rewrite(DuckBridge.rewrite(
                AccessBridge.rewrite(ShutOverrides.renameOverrides(className, base), Linker.getOpenings()),
                Linker.getEverDucks())), Linker.getOpenings()), this.adopted.get());
        bridged = Adoption.rewriteAdded(bridged, Linker.getAddedConstructors());
        if (bridged != base) {
            bridged = OldClasses.raiseIfNeeded(bridged, loader);
        }
        dumpLoad(className, bytes, mixed, bridged);
        return bridged == base ? mixed : bridged;
    }

    private static boolean isHotwireItself(String className, @Nullable ProtectionDomain domain) {
        String name = className.replace('.', '/');
        if (name.startsWith("dev/moon/hotwire/fabric/") && !name.startsWith("dev/moon/hotwire/fabric/harness/")) {
            return true;
        }
        CodeSource own = Linker.class.getProtectionDomain().getCodeSource();
        CodeSource source = domain == null ? null : domain.getCodeSource();
        return own != null && source != null && Objects.equals(own.getLocation(), source.getLocation());
    }

    static boolean isJdkProxy(String className, byte[] bytes) {
        int simple = Math.max(className.lastIndexOf('/'), className.lastIndexOf('.')) + 1;
        return className.startsWith("$Proxy", simple)
                && "java/lang/reflect/Proxy".equals(ClassHeader.of(bytes).superName());
    }

    private static void dumpLoad(String className, byte[] given, byte @Nullable [] mixed, byte[] returned) {
        String folder = Flags.DUMP;
        String part = Flags.DUMP_LOAD;
        if (folder == null || part == null || !className.contains(part)) {
            return;
        }
        try {
            Path base = Path.of(folder).resolve(className.replace('/', '.') + ".load");
            Files.createDirectories(base);
            Files.write(base.resolve("given.class"), given);
            if (mixed != null) {
                Files.write(base.resolve("mixed.class"), mixed);
            }
            Files.write(base.resolve("returned.class"), returned);
        } catch (IOException e) {
            LOGGER.warn("[Hotwire] could not write the load-time bytes of {}", className, e);
        }
    }
}
