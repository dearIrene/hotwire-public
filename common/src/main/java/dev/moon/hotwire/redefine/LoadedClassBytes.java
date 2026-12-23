package dev.moon.hotwire.redefine;

import com.google.errorprone.annotations.CanIgnoreReturnValue;
import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.jvm.ClassPathIndex;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LoadedClassBytes {
    private static final Logger LOGGER = LoggerFactory.getLogger(LoadedClassBytes.class);

    private final Instrumentation instrumentation;

    private final DefinedClasses knownBytes = new DefinedClasses();

    private final Map<Class<?>, String> unreadable = Collections.synchronizedMap(new WeakHashMap<>());

    private final Set<String> loadedAs = ConcurrentHashMap.newKeySet();

    private static final DefinedClasses DEFINED = new DefinedClasses(new DefinedClasses.Jars() {
        @Override
        public @Nullable Path findWithSame(String name, byte[] bytes) {
            return ClassPathIndex.findJarWithSame(name + ".class", bytes);
        }

        @Override
        public byte @Nullable [] read(String name, Path jar) {
            return ClassPathIndex.read(name + ".class", jar);
        }

        @Override
        public byte @Nullable [] readArmed(String name, Path jar, String mod) {
            byte[] bytes = ClassPathIndex.read(name + ".class", jar);
            return bytes == null ? null : TripwireSites.armAgain(name, bytes, mod);
        }

        @Override
        public Collection<String> list(Path jar) {
            return ClassPathIndex.listClasses(jar);
        }
    });

    static {
        ClassPathIndex.onLeaving(DEFINED::writeFrom);
    }
    private final DefinedClasses definedAs = DEFINED;

    LoadedClassBytes(Instrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    public void onLoaded(String internal, byte[] bytes) {
        String name = internal.intern();
        this.definedAs.put(name, bytes);
        this.loadedAs.add(name);
    }

    public void onDefined(String internal, byte[] bytes) {
        if (this.loadedAs.contains(internal)) {
            LOGGER.info("[Hotwire] another loader's copy of {} is not the game's, which is known as it loaded",
                    internal);
            return;
        }
        this.definedAs.put(internal, bytes);
        this.definedAs.forgetInGame(internal);
    }

    public static void closeDefined() {
        DEFINED.close();
    }

    public static String describeWrites() {
        long[] taken = DEFINED.takeWrites();
        return taken[0] == 0 ? "" : "; the classes' file in the pause: " + taken[0] + " writes, "
                + taken[1] / 1_000_000 + " ms in all, the slowest " + taken[2] / 1_000_000 + " ms";
    }

    @CanIgnoreReturnValue
    public static boolean recordDefinedInGame(String internal, byte[] bytes, ClassLoader loader) {
        boolean written = DEFINED.put(internal, bytes);

        DEFINED.markInGame(internal, System.identityHashCode(loader));
        return written;
    }

    @CanIgnoreReturnValue
    public static boolean recordArmedInGame(String internal, byte[] unarmed, byte[] armed, String mod,
            ClassLoader loader) {
        boolean written = DEFINED.putArmed(internal, unarmed, armed, mod);
        DEFINED.markInGame(internal, System.identityHashCode(loader));
        return written;
    }

    public void onDefinedInGame(String internal, byte[] bytes, ClassLoader loader) {
        recordDefinedInGame(internal, bytes, loader);
    }

    public static byte @Nullable [] findDefinedEarly(Class<?> type) {
        if (type.isHidden()) {
            return null;
        }
        String name = Type.getInternalName(type);
        return DEFINED.isInGame(name, System.identityHashCode(type.getClassLoader())) ? DEFINED.find(name) : null;
    }

    public byte @Nullable [] findAsLoaded(String internal) {
        return this.loadedAs.contains(internal) ? this.definedAs.find(internal) : null;
    }

    public byte @Nullable [] findDefinedInGame(Class<?> type) {
        String name = Type.getInternalName(type);
        return this.definedAs.isInGame(name, System.identityHashCode(type.getClassLoader())) ? this.definedAs.find(name)
                : null;
    }

    public @Nullable Path findJarCopy(Class<?> type, String name) {
        return this.isDefinitionKnown(type, name) ? this.definedAs.findJar(name) : null;
    }

    public long findDefinedSum(Class<?> type, String name) {
        return this.isDefinitionKnown(type, name) ? this.definedAs.findSum(name) : -1;
    }

    byte @Nullable [] findUnarmed(Class<?> type, String name) {
        Path jar = this.isDefinitionKnown(type, name) ? this.definedAs.findArmedJar(name) : null;
        if (jar == null) {
            return null;
        }
        ZipEntry listed = ClassPathIndex.findListed(name + ".class", jar);
        if (listed == null) {
            return null;
        }
        byte[] bytes = ClassPathIndex.read(name + ".class", jar);
        return bytes != null && ClassFacts.isOf(bytes, listed.getSize(), listed.getCrc()) ? bytes : null;
    }

    private boolean isDefinitionKnown(Class<?> type, String name) {
        return this.loadedAs.contains(name)
                || this.definedAs.isInGame(name, System.identityHashCode(type.getClassLoader()));
    }

    void remember(Class<?> type, byte[] bytes) {
        this.knownBytes.put(Type.getInternalName(type), bytes);
        HandlerGuards.forget(Type.getInternalName(type));
        TripwireSites.forgetUnlessSited(Type.getInternalName(type), bytes);
    }

    void rememberAll(Map<Class<?>, byte[]> classes) {
        classes.forEach((type, bytes) -> this.knownBytes.put(Type.getInternalName(type), bytes));
        classes.forEach((type, bytes) -> {
            HandlerGuards.forget(Type.getInternalName(type));
            TripwireSites.forgetUnlessSited(Type.getInternalName(type), bytes);
        });
    }

    public static final String ERROR_STATE = "invalid class";

    public byte @Nullable [] findKnown(Class<?> type) {
        return this.knownBytes.find(Type.getInternalName(type));
    }

    public Map<String, byte[]> readCurrent(Collection<Class<?>> types) throws RebuildException {
        return this.read(types, null);
    }

    public Map<String, byte[]> makeGameClassReader(Collection<Class<?>> types, List<String> refusedOut)
            throws RebuildException {
        List<Class<?>> rest = new ArrayList<>();
        Map<String, byte[]> above = new LinkedHashMap<>();
        for (Class<?> type : types) {
            byte[] bytes = this.knownBytes.has(Type.getInternalName(type)) ? null : readAboveGame(type);
            if (bytes == null) {
                rest.add(type);
            } else {
                above.put(Type.getInternalName(type), bytes);
            }
        }
        Map<String, byte[]> out = new LinkedHashMap<>(above);
        out.putAll(this.read(rest, refusedOut));
        return out;
    }

    @SuppressWarnings("ReferenceEquality")
    private static byte @Nullable [] readAboveGame(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        ClassLoader game = LoadedClassBytes.class.getClassLoader();
        boolean above = false;
        for (ClassLoader at = game == null ? null : game.getParent(); at != null && !above; at = at.getParent()) {
            above = at == loader;
        }
        if (!above) {
            return null;
        }
        String name = Type.getInternalName(type);
        try (InputStream in = loader.getResourceAsStream(name + ".class")) {
            if (in == null) {
                return null;
            }
            byte[] bytes = in.readAllBytes();
            return isOf(type, bytes) ? bytes : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isOf(Class<?> type, byte[] bytes) {
        ClassHeader header = ClassHeader.of(bytes);
        Class<?> parent = type.getSuperclass();
        String superName = type.isInterface() || parent == null ? "java/lang/Object" : Type.getInternalName(parent);
        List<String> interfaces = new ArrayList<>();
        for (Class<?> face : type.getInterfaces()) {
            interfaces.add(Type.getInternalName(face));
        }
        return header.name().equals(Type.getInternalName(type)) && superName.equals(header.superName())
                && interfaces.equals(header.interfaces());
    }

    public Map<String, byte[]> read(Collection<Class<?>> types, @Nullable List<String> refusedOut)
            throws RebuildException {
        Map<String, byte[]> current = new ConcurrentHashMap<>();
        Map<String, Class<?>> byName = new LinkedHashMap<>();
        Map<String, String> refused = new LinkedHashMap<>();
        for (Class<?> type : types) {
            String name = Type.getInternalName(type);
            byte[] known = this.knownBytes.find(name);
            if (known == null) {
                boolean asLoaded = this.loadedAs.remove(name);
                boolean inGame = this.definedAs.takeInGame(name, System.identityHashCode(type.getClassLoader()));
                known = asLoaded || inGame ? this.definedAs.find(name) : null;
                if (known != null) {
                    this.knownBytes.putIfAbsent(name, known);
                }
            }
            String why = this.unreadable.get(type);
            if (why != null) {
                refused.put(name, why);
            } else if (known == null) {
                byName.put(name, type);
            } else {
                current.put(name, known);
            }
        }

        if (!byName.isEmpty() && ClassRebuilder.isMixOnly()) {
            if (refusedOut == null) {
                throw new RebuildException("the switch cache leaves " + byName.keySet() + " to the first switch that"
                        + " needs it: the JVM's read stops every thread");
            }
            byName.clear();
        }
        long start = System.nanoTime();
        boolean stopped = !byName.isEmpty() && this.capture(byName, current, refused);
        this.fillRefused(byName, current, refused);
        refused.forEach((name, why) -> {
            Class<?> type = byName.get(name);
            if (type != null) {
                this.unreadable.put(type, why);
            }
        });
        List<String> named = new ArrayList<>();
        refused.forEach((name, why) -> named.add(name.replace('/', '.') + " (" + why + ")"));
        if (refusedOut != null) {
            refusedOut.addAll(named);
        } else if (!named.isEmpty()) {
            throw new RebuildException("the JVM could not give back the bytes of " + named);
        }
        long end = System.nanoTime();

        for (String name : byName.keySet()) {
            byte[] bytes = current.get(name);
            if (bytes != null) {
                this.knownBytes.putIfAbsent(name, bytes);
            }
        }
        if (!byName.isEmpty()) {
            LOGGER.info("[Hotwire] the JVM gave back {} classes in {} ms, {}: {}", byName.size(),
                    (end - start) / 1_000_000, stopped ? "every thread stopped" : "no thread stopped",
                    List.copyOf(byName.keySet()).subList(0, Math.min(12, byName.size())));
        }
        return current;
    }

    private void fillRefused(Map<String, Class<?>> byName, Map<String, byte[]> current,
            Map<String, String> refused) {
        List<String> served = new ArrayList<>();
        for (String name : List.copyOf(refused.keySet())) {
            Class<?> type = byName.get(name);
            byte[] bytes = type == null ? null : this.definedAs.find(name);
            if (type != null && bytes != null && isOf(type, bytes)) {
                current.put(name, bytes);
                refused.remove(name);
                served.add(name);
            }
        }
        if (!served.isEmpty()) {
            LOGGER.info("[Hotwire] the JVM would not give back {} classes; the bytes they were defined with stand"
                    + " in: {}", served.size(), served.subList(0, Math.min(8, served.size())));
        }
    }

    @CanIgnoreReturnValue
    boolean capture(Map<String, Class<?>> byName, Map<String, byte[]> current, Map<String, String> refused)
            throws RebuildException {
        boolean stopped = RetransformReader.capture(this.instrumentation, byName, current, refused);
        for (String name : byName.keySet()) {
            if (!current.containsKey(name)) {
                refused.putIfAbsent(name, "the JVM gave no bytes for it");
            }
        }
        return stopped;
    }
}
