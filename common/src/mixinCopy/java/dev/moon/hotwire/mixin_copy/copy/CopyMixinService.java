package dev.moon.hotwire.mixin_copy.copy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.launch.platform.container.ContainerHandleVirtual;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IAdviceProvider;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IFeatureValidator;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.IMixinInternal;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;

public final class CopyMixinService extends MixinServiceAbstract
        implements IClassProvider, IClassBytecodeProvider, ITransformerProvider, IClassTracker {
    static final String NAME = "HotwireCopy";

    private static final String GAME_NAME = "Knot/Fabric";

    private static Map<String, byte[]> classes = Map.of();
    private static Function<String, byte @Nullable []> more = name -> null;
    private static Map<String, byte[]> resources = Map.of();
    private static final String SHAPES = "dev.moon.hotwire.mixin_copy.copy.";
    private static final String SHAPE_TAG = "$for$";
    private static final Pattern SHAPE = Pattern.compile("\"plugin\"\\s*:\\s*\"(" + Pattern.quote(SHAPES)
            + "(?:Retained|Live)PluginShape)\"");
    private static final ThreadLocal<@Nullable String> SHAPE_CONFIG = new ThreadLocal<>();
    private static List<String> shared = List.of();

    private static final String EXACT = "=";

    private static boolean isShared(String name) {
        for (String entry : shared) {
            if (!entry.startsWith(EXACT)) {
                if (name.startsWith(entry)) {
                    return true;
                }
            } else if (name.startsWith(entry.substring(1))
                    && (name.length() == entry.length() - 1 || name.charAt(entry.length() - 1) == '$')) {
                return true;
            }
        }
        return false;
    }
    private static ClassLoader live = ClassLoader.getPlatformClassLoader();

    private static Function<String, @Nullable InputStream> liveResources = name -> live.getResourceAsStream(name);
    private static @Nullable BiConsumer<String, String> log;
    private static String side = "CLIENT";
    private static @Nullable String obfuscationContext;

    private static Function<String, @Nullable Object> livePlugins = mixinPackage -> null;
    private static BiFunction<String, String, @Nullable Object> liveMixins = (target, mixin) -> null;
    private static @Nullable IMixinTransformer transformer;

    private static @Nullable IMixinTransformerFactory factory;

    private static final List<String> OWN = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.",
            "org.spongepowered.", "org.objectweb.asm.", "com.google.", "com.llamalad7.mixinextras.",
            "com.bawnorton.mixinsquared.", "gg.essential.lib.mixinextras.", "dev.moon.hotwire.mixin_copy.");

    private static volatile List<String> extras = List.of();

    static void setExtras(List<String> packages) {
        extras = List.copyOf(packages);
    }

    private static boolean isCopyOwn(String name) {
        for (String prefix : extras) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        for (String prefix : OWN) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static final Map<String, ProtectionDomain> DOMAINS = new ConcurrentHashMap<>();

    static @Nullable ProtectionDomain findDomainOf(String name) {
        URL file = live.getResource(name.replace('.', '/') + ".class");
        if (file == null) {
            return null;
        }
        String at = file.toString();
        String jar = at.startsWith("jar:") && at.contains("!/") ? at.substring("jar:".length(), at.indexOf("!/"))
                : at.substring(0, at.length() - (name.replace('.', '/') + ".class").length());
        return DOMAINS.computeIfAbsent(jar, key -> {
            try {
                return new ProtectionDomain(new CodeSource(URI.create(key).toURL(), (Certificate[]) null), null);
            } catch (MalformedURLException | IllegalArgumentException e) {
                return new ProtectionDomain(null, null);
            }
        });
    }

    private static final class JdkPackages {
        private static final Set<String> PACKAGES = ModuleLayer.boot().modules().stream()
                .flatMap(module -> module.getPackages().stream()).collect(Collectors.toUnmodifiableSet());

        static boolean isJdks(String name) {
            int dot = name.lastIndexOf('.');
            return dot > 0 && PACKAGES.contains(name.substring(0, dot));
        }
    }

    static final ClassLoader MODS = new ClassLoader(CopyMixinService.class.getClassLoader()) {
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (this.getClassLoadingLock(name)) {
                if (isShared(name)) {
                    return live.loadClass(name);
                }
                Class<?> loaded = this.findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }

                if (!isCopyOwn(name) && !JdkPackages.isJdks(name)) {
                    byte[] bytes = findBytesOf(name.replace('.', '/'));
                    if (bytes != null) {
                        return this.defineClass(name, bytes, 0, bytes.length, findDomainOf(name));
                    }
                }

                try {
                    return super.loadClass(name, resolve);
                } catch (ClassNotFoundException absent) {
                    byte[] bytes = findBytesOf(name.replace('.', '/'));
                    if (bytes == null) {
                        throw absent;
                    }
                    return this.defineClass(name, bytes, 0, bytes.length, findDomainOf(name));
                }
            }
        }

        @Override
        protected @Nullable URL findResource(String name) {
            return live.getResource(name);
        }

        @Override
        protected Enumeration<URL> findResources(String name) throws IOException {
            return live.getResources(name);
        }
    };

    static void startMix(Map<String, byte[]> classes, Map<String, byte[]> resources, ClassLoader live,
            List<String> shared, Function<String, byte @Nullable []> more, @Nullable BiConsumer<String, String> log,
            String side, @Nullable String obfuscationContext, Function<String, @Nullable InputStream> liveResources) {
        CopyMixinService.classes = classes;
        CopyMixinService.resources = tagShapes(resources);
        CopyMixinService.live = live;
        CopyMixinService.shared = shared;
        CopyMixinService.more = more;
        CopyMixinService.log = log;
        CopyMixinService.side = side;
        CopyMixinService.obfuscationContext = obfuscationContext;
        CopyMixinService.liveResources = liveResources;
    }

    private static final Map<String, Boolean> ANSWERS = new ConcurrentHashMap<>();

    static void recordAnswer(String target, String mixin, boolean answer) {
        ANSWERS.put(target + ' ' + mixin, answer);
    }

    static Map<String, Boolean> takeAnswers() {
        Map<String, Boolean> all = new HashMap<>(ANSWERS);
        ANSWERS.clear();
        return all;
    }

    static void setLivePlugins(Function<String, @Nullable Object> plugins,
            BiFunction<String, String, @Nullable Object> mixins) {
        livePlugins = plugins;
        liveMixins = mixins;
    }

    static @Nullable Object findLivePlugin(String mixinPackage) {
        return livePlugins.apply(mixinPackage);
    }

    private static Map<String, byte[]> tagShapes(Map<String, byte[]> handed) {
        Map<String, byte[]> tagged = null;
        for (Map.Entry<String, byte[]> entry : handed.entrySet()) {
            if (!entry.getKey().endsWith(".json")) {
                continue;
            }
            String text = new String(entry.getValue(), StandardCharsets.UTF_8);
            Matcher shape = SHAPE.matcher(text);
            if (shape.find()) {
                if (tagged == null) {
                    tagged = new HashMap<>(handed);
                }
                String named = shape.group(1) + SHAPE_TAG + HexFormat.of().formatHex(
                        entry.getKey().getBytes(StandardCharsets.UTF_8));
                tagged.put(entry.getKey(), (text.substring(0, shape.start(1)) + named + text.substring(shape.end(1)))
                        .getBytes(StandardCharsets.UTF_8));
            }
        }
        return tagged == null ? handed : tagged;
    }

    static @Nullable String takeShapeConfig() {
        String config = SHAPE_CONFIG.get();
        SHAPE_CONFIG.remove();
        return config;
    }

    static byte @Nullable [] findConfig(String name) {
        return resources.get(name);
    }

    static byte @Nullable [] findConfigOf(String mixinPackage) {
        Pattern wanted = Pattern.compile("\"package\"\\s*:\\s*\"" + Pattern.quote(mixinPackage) + "\"");
        for (byte[] bytes : resources.values()) {
            if (wanted.matcher(new String(bytes, StandardCharsets.UTF_8)).find()) {
                return bytes;
            }
        }
        return null;
    }

    static void transformLive(Object plugin, String target, ClassNode node, String mixin) {
        try {
            for (MethodNode method : node.methods) {
                for (AbstractInsnNode insn : method.instructions.toArray()) {
                    if (insn instanceof FrameNode) {
                        method.instructions.remove(insn);
                    }
                }
            }
            ClassWriter out = new ClassWriter(0);
            node.accept(out);
            Class<?> visitor = live.loadClass("org.objectweb.asm.ClassVisitor");
            Class<?> nodeType = live.loadClass("org.objectweb.asm.tree.ClassNode");
            Class<?> readerType = live.loadClass("org.objectweb.asm.ClassReader");
            Class<?> writerType = live.loadClass("org.objectweb.asm.ClassWriter");
            Class<?> pluginType = live.loadClass("org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin");
            Class<?> infoType = live.loadClass("org.spongepowered.asm.mixin.extensibility.IMixinInfo");
            Object theirs = nodeType.getConstructor().newInstance();
            Object reader = readerType.getConstructor(byte[].class).newInstance((Object) out.toByteArray());
            readerType.getMethod("accept", visitor, int.class).invoke(reader, theirs, 0);
            pluginType.getMethod("preApply", String.class, nodeType, String.class, infoType).invoke(plugin, target,
                    theirs, mixin, liveMixins.apply(target, mixin));
            Object back = writerType.getConstructor(int.class).newInstance(0);
            nodeType.getMethod("accept", visitor).invoke(theirs, back);
            ClassNode read = new ClassNode();
            new ClassReader((byte[]) writerType.getMethod("toByteArray").invoke(back)).accept(read, 0);
            mergeInto(node, read);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("the game's plugin of " + mixin + " failed on " + target + ": "
                    + e.getCause(), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("the game's plugin of " + mixin + " could not be handed " + target + ": "
                    + e, e);
        }
    }

    private static void mergeInto(ClassNode node, ClassNode read) throws IllegalAccessException {
        Map<String, MethodNode> methods = new HashMap<>();
        node.methods.forEach(method -> methods.put(method.name + method.desc, method));
        List<MethodNode> merged = new ArrayList<>();
        for (MethodNode made : read.methods) {
            MethodNode same = methods.get(made.name + made.desc);
            if (same == null) {
                merged.add(made);
                continue;
            }
            if (!Arrays.equals(writeAlone(same), writeAlone(made))) {
                for (Field field : MethodNode.class.getFields()) {
                    if (!Modifier.isStatic(field.getModifiers())) {
                        field.set(same, field.get(made));
                    }
                }
            }
            merged.add(same);
        }
        node.methods.clear();
        node.methods.addAll(merged);
        Map<String, FieldNode> fields = new HashMap<>();
        node.fields.forEach(field -> fields.put(field.name + field.desc, field));
        List<FieldNode> sameFields = new ArrayList<>();
        for (FieldNode made : read.fields) {
            FieldNode same = fields.get(made.name + made.desc);
            if (same != null) {
                same.access = made.access;
                same.signature = made.signature;
                same.value = made.value;
            }
            sameFields.add(same != null ? same : made);
        }
        node.fields.clear();
        node.fields.addAll(sameFields);
        for (Field field : ClassNode.class.getFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !field.getName().equals("methods")
                    && !field.getName().equals("fields")) {
                field.set(node, field.get(read));
            }
        }
    }

    private static byte[] writeAlone(MethodNode method) {
        ClassNode alone = new ClassNode();
        alone.version = 52;
        alone.name = "x";
        alone.superName = "java/lang/Object";
        alone.methods.add(method);
        ClassWriter out = new ClassWriter(0);
        alone.accept(out);
        return out.toByteArray();
    }

    static void endMix() {
        classes = Map.of();
        resources = Map.of();
    }

    static @Nullable BiConsumer<String, String> getLog() {
        return log;
    }

    static String getSide() {
        return side;
    }

    static @Nullable String getObfuscationContext() {
        return obfuscationContext;
    }

    static @Nullable IMixinTransformer getTransformer() {
        return transformer;
    }

    static @Nullable IMixinTransformerFactory getFactory() {
        return factory;
    }

    static void setTransformer(IMixinTransformer made) {
        transformer = made;
    }

    @Override
    protected ILogger createLogger(String name) {
        return new CopyLogger(name);
    }

    @Override
    public String getName() {
        return GAME_NAME;
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public MixinEnvironment.Phase getInitialPhase() {
        return MixinEnvironment.Phase.PREINIT;
    }

    @Override
    public void offer(IMixinInternal internal) {
        if (internal instanceof IMixinTransformerFactory offered) {
            IMixinTransformer made = offered.createTransformer();
            transformer = made;
            factory = offered;

            MixinEnvironment.getCurrentEnvironment().setActiveTransformer(made);
        }
        super.offer(internal);
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMaxCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_25;
    }

    @Override
    public IClassProvider getClassProvider() {
        return this;
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return this;
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return this;
    }

    @Override
    public IClassTracker getClassTracker() {
        return this;
    }

    @Override
    public @Nullable IMixinAuditTrail getAuditTrail() {
        return null;
    }

    @Override
    public IFeatureValidator getFeatureValidator() {
        return IFeatureValidator.ALLOW_ALL;
    }

    @Override
    public IAdviceProvider getAdviceProvider() {
        return (required, requiredString) -> "Hotwire's copy of Mixin cannot run a config that needs " + requiredString;
    }

    @Override
    public Collection<String> getPlatformAgents() {
        return List.of();
    }

    @Override
    public IContainerHandle getPrimaryContainer() {
        return new ContainerHandleVirtual(NAME);
    }

    @Override

    public @Nullable InputStream getResourceAsStream(String name) {
        byte[] bytes = resources.get(name);
        return bytes == null ? liveResources.apply(name) : new ByteArrayInputStream(bytes);
    }

    @Override
    @Deprecated
    @SuppressWarnings({"deprecation", "InlineMeSuggester"})
    public URL[] getClassPath() {
        return new URL[0];
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        return MODS.loadClass(name);
    }

    @Override
    public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
        int tag = name.indexOf(SHAPE_TAG);
        if (tag > 0 && name.startsWith(SHAPES)) {
            SHAPE_CONFIG.set(new String(HexFormat.of().parseHex(name.substring(tag + SHAPE_TAG.length())),
                    StandardCharsets.UTF_8));
            return this.findClass(name.substring(0, tag));
        }
        return this.findClass(name);
    }

    @Override
    public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, CopyMixinService.class.getClassLoader());
    }

    @Override
    public ClassNode getClassNode(String name) throws ClassNotFoundException {
        return this.getClassNode(name, true);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers) throws ClassNotFoundException {
        return this.getClassNode(name, runTransformers, 0);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws ClassNotFoundException {
        String internal = name.replace('.', '/');
        byte[] bytes = findBytesOf(internal);
        if (bytes == null) {
            bytes = fromLoader(internal);
        }
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, readerFlags);
        return node;
    }

    static byte @Nullable [] findBytesOf(String internal) {
        byte[] given = classes.get(internal);
        return given != null ? given : more.apply(internal);
    }

    private static byte[] fromLoader(String internal) throws ClassNotFoundException {
        try (InputStream in = CopyMixinService.class.getClassLoader().getResourceAsStream(internal + ".class")) {
            if (in == null) {
                throw new ClassNotFoundException(internal.replace('/', '.'));
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new ClassNotFoundException(internal.replace('/', '.'), e);
        }
    }

    @Override
    public Collection<ITransformer> getTransformers() {
        return List.of();
    }

    @Override
    public Collection<ITransformer> getDelegatedTransformers() {
        return List.of();
    }

    @Override
    public void addTransformerExclusion(String name) {
    }

    @Override
    public void registerInvalidClass(String className) {
    }

    @Override
    public boolean isClassLoaded(String className) {
        return false;
    }

    @Override
    public String getClassRestrictions(String className) {
        return "";
    }
}
