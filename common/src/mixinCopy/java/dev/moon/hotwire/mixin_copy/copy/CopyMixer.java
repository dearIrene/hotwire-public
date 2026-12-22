package dev.moon.hotwire.mixin_copy.copy;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.ArgsClassGenerator;
import org.spongepowered.asm.mixin.throwables.MixinError;
import org.spongepowered.asm.mixin.throwables.MixinException;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.extensions.ExtensionClassExporter;
import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.MixinService;

public final class CopyMixer implements Function<Object[], Object[]> {
    private static final String ARGS_PREFIX = "org/spongepowered/asm/synthetic/args/Args$";
    private static final byte[] NOT_MIXED = new byte[0];
    private static final byte[] ARGS_BYTES = ARGS_PREFIX.getBytes(StandardCharsets.UTF_8);

    public static final List<String> EXTENSIONS = List.of("com.llamalad7.mixinextras.MixinExtrasBootstrap",
            "com.bawnorton.mixinsquared.MixinSquaredBootstrap");
    private static final String SERVICE_KEY = "MixinExtrasServiceInstance";
    private static final String EXTRAS_BOOTSTRAP = "MixinExtrasBootstrap";

    private boolean booted;

    private List<String> extensions = EXTENSIONS;
    private @Nullable String running;
    private @Nullable ClassLoader live;

    @Override
    @SuppressWarnings("unchecked")

    public Object[] apply(Object[] request) {
        List<String> targets = (List<String>) request[0];
        this.live = (ClassLoader) request[5];
        List<String> configs = (List<String>) request[3];
        String sessionId = (String) request[4];
        Map<String, String> modIds = (Map<String, String>) request[10];
        Map<String, Integer> levels = (Map<String, Integer>) request[11];
        CopyMixinService.startMix((Map<String, byte[]>) request[1], (Map<String, byte[]>) request[2],
                (ClassLoader) request[5], (List<String>) request[6], (Function<String, byte @Nullable []>) request[7],
                (BiConsumer<String, String>) request[8], (String) request[9], (String) request[12],
                (Function<String, @Nullable InputStream>) request[18]);
        String compatibility = (String) request[13];
        BooleanSupplier stop = (BooleanSupplier) request[14];
        Map<String, Integer> orders = (Map<String, Integer>) request[15];
        CopyMixinService.setLivePlugins((Function<String, @Nullable Object>) request[16],
                (BiFunction<String, String, @Nullable Object>) request[17]);
        if (request.length > 20 && request[19] instanceof List<?> given && !given.isEmpty()) {
            this.extensions = (List<String>) given;
            this.running = (String) request[20];
            List<String> packages = new ArrayList<>();
            for (String bootstrap : this.extensions) {
                if (bootstrap.endsWith(EXTRAS_BOOTSTRAP)) {
                    packages.add(bootstrap.substring(0, bootstrap.length() - EXTRAS_BOOTSTRAP.length()));
                }
            }
            CopyMixinService.setExtras(packages);
        }
        if (request.length > 22 && request[22] instanceof Optional<?> views) {
            ModsView.use((Supplier<?>) views.orElse(null));
        }

        Thread thread = Thread.currentThread();
        ClassLoader context = thread.getContextClassLoader();
        thread.setContextClassLoader(CopyMixinService.getMods());
        try {
            return this.mixAll(targets, (Set<String>) request[21], configs, sessionId, modIds, levels,
                    compatibility, stop, orders);
        } finally {
            thread.setContextClassLoader(context);
            CopyMixinService.endMix();
        }
    }

    private Object[] mixAll(List<String> targets, Set<String> whole, List<String> configs, String sessionId,
            Map<String, String> modIds, Map<String, Integer> levels, @Nullable String compatibility,
            BooleanSupplier stop, Map<String, Integer> orders) {
        long[] stages = new long[4];
        long start = System.nanoTime();

        CopyMixinService.takeAnswers();
        boolean first = !this.booted;
        if (first) {
            MixinBootstrap.init();
            setSide(CopyMixinService.getSide());
            String obfuscation = CopyMixinService.getObfuscationContext();
            if (obfuscation != null) {
                MixinEnvironment.getDefaultEnvironment().setObfuscationContext(obfuscation);
            }
            for (String extension : this.extensions) {
                bootExtension(extension);
            }
            checkRunning(this.running);
            bridgeCancellers(this.live);
            this.booted = true;
        }

        setCompatibility(compatibility == null ? getHighestLevel()
                : MixinEnvironment.CompatibilityLevel.valueOf(compatibility));
        PluginStarts.begin();
        long booted = System.nanoTime();
        addConfigs(configs);
        decorate(modIds, levels);
        LaunchedLists.keep(orders.keySet());
        long added = System.nanoTime();
        IMixinTransformer transformer = prepare(sessionId, first);
        leaveOutExport(transformer);
        orderAsLaunched(transformer, orders);
        long prepared = System.nanoTime();
        Set<String> asked = new HashSet<>(targets);
        Map<String, byte[]> done = new HashMap<>();
        Map<String, byte[]> mixed = new LinkedHashMap<>();
        for (String target : targets) {
            if (stop.getAsBoolean()) {
                break;
            }
            byte[] bytes = done.get(target);
            if (bytes == null) {
                mixAbove(transformer, target, asked, whole, hasMixinBelowAnother(target), new HashSet<>(), done);
                bytes = mix(transformer, target);
                done.put(target, bytes);
            }
            mixed.put(target, bytes);
        }
        stages[0] = booted - start;
        stages[1] = added - booted;
        stages[2] = prepared - added;
        stages[3] = System.nanoTime() - prepared;
        return new Object[] {mixed, stages, collectArgsShapes(transformer, mixed),
                collectGenerated(transformer, mixed), CopyMixinService.takeAnswers(),
                CopyMixinService.getMods().getDefined()};
    }

    private static void mixAbove(IMixinTransformer transformer, String type, Set<String> asked, Set<String> whole,
            boolean deep, Set<String> seen, Map<String, byte[]> done) {
        ClassInfo info = findInfo(type);
        if (info == null) {
            return;
        }
        List<String> above = new ArrayList<>(info.getInterfaces());
        if (info.getSuperName() != null) {
            above.addFirst(info.getSuperName());
        }
        for (String name : above) {
            if (name.startsWith("java/") || !seen.add(name)) {
                continue;
            }
            mixAbove(transformer, name, asked, whole, deep, seen, done);
            if (done.containsKey(name)) {
                continue;
            }
            if (asked.contains(name)) {
                done.put(name, mix(transformer, name));
            } else if (deep && (whole.contains(name) || !CopyMixinService.isHanded(name))
                    && !findMixinsOf(name).isEmpty()) {
                try {
                    done.put(name, mix(transformer, name));
                } catch (IllegalStateException e) {
                    done.put(name, NOT_MIXED);
                }
            }
        }
    }

    private static boolean hasMixinBelowAnother(String target) {
        for (IMixinInfo mixin : findMixinsOf(target)) {
            ClassInfo own = findInfo(mixin.getClassRef());
            if (own != null && !"java/lang/Object".equals(own.getSuperName())) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static Set<IMixinInfo> findMixinsOf(String type) {
        ClassInfo info = findInfo(type);
        try {
            return info == null ? Set.of()
                    : (Set<IMixinInfo>) CopyMixinInternals.reset().classInfoMixins().get(info);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Mixin's copy would not say which mixins aim at " + type + ": " + e, e);
        }
    }

    private static @Nullable ClassInfo findInfo(String type) {
        ClassInfo known = ClassInfo.fromCache(type);
        return known != null || CopyMixinService.findBytesOf(type) == null ? known : ClassInfo.forName(type);
    }

    private static Map<String, byte[]> collectGenerated(IMixinTransformer transformer, Map<String, byte[]> mixed) {
        Map<String, byte[]> made = new LinkedHashMap<>();
        try {
            Object extensions = transformer.getExtensions();
            Field generators = extensions.getClass().getDeclaredField("generators");
            generators.setAccessible(true);
            for (Object generator : (List<?>) generators.get(extensions)) {
                if (!generator.getClass().getName().endsWith(".InnerClassGenerator")) {
                    continue;
                }
                Field inner = generator.getClass().getDeclaredField("innerClasses");
                inner.setAccessible(true);

                Map<?, ?> noted = (Map<?, ?>) inner.get(generator);
                Set<Object> done = new HashSet<>();
                while (true) {
                    List<Object> names = new ArrayList<>(noted.keySet());
                    names.removeAll(done);
                    if (names.isEmpty()) {
                        break;
                    }
                    done.addAll(names);
                    for (Object key : names) {
                        String name = String.valueOf(key).replace('.', '/');
                        if (isBesideAny(name, mixed.keySet())) {
                            byte[] bytes = transformer.generateClass(MixinEnvironment.getCurrentEnvironment(),
                                    name.replace('/', '.'));
                            if (bytes != null) {
                                made.put(name, bytes);
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Mixin's copy would not say which inner classes it generated: " + e, e);
        }
        return made;
    }

    private static boolean isBesideAny(String name, Set<String> targets) {
        for (int at = name.indexOf('$'); at > 0; at = name.indexOf('$', at + 1)) {
            if (targets.contains(name.substring(0, at))) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> collectArgsShapes(IMixinTransformer transformer, Map<String, byte[]> mixed) {
        Set<String> referenced = new TreeSet<>();
        for (byte[] bytes : mixed.values()) {
            if (!contains(bytes, ARGS_BYTES)) {
                continue;
            }
            new ClassReader(bytes).accept(new ClassRemapper(new ClassWriter(0), new Remapper() {
                @Override
                public String map(String name) {
                    if (name.startsWith(ARGS_PREFIX)) {
                        referenced.add(name);
                    }
                    return name;
                }
            }), 0);
        }
        Map<String, String> shapes = new LinkedHashMap<>();
        if (referenced.isEmpty()) {
            return shapes;
        }
        try {
            Object extensions = transformer.getExtensions();
            Field generators = extensions.getClass().getDeclaredField("generators");
            generators.setAccessible(true);
            for (Object generator : (List<?>) generators.get(extensions)) {
                if (!(generator instanceof ArgsClassGenerator args)) {
                    continue;
                }
                Field byName = ArgsClassGenerator.class.getDeclaredField("nameToClass");
                byName.setAccessible(true);
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) byName.get(args)).entrySet()) {
                    String name = String.valueOf(entry.getKey()).replace('.', '/');
                    if (referenced.contains(name)) {
                        Field desc = entry.getValue().getClass().getDeclaredField("desc");
                        desc.setAccessible(true);
                        shapes.put(name, String.valueOf(desc.get(entry.getValue())));
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Mixin's copy would not say its Args classes' shapes: " + e, e);
        }
        return shapes;
    }

    private static boolean contains(byte[] bytes, byte[] part) {
        for (int at = 0; at <= bytes.length - part.length; at++) {
            if (bytes[at] == part[0] && Arrays.equals(bytes, at, at + part.length, part, 0, part.length)) {
                return true;
            }
        }
        return false;
    }

    private static void addConfigs(List<String> configs) {
        for (String config : configs) {
            try {
                Mixins.addConfiguration(config);
            } catch (MixinError | MixinException e) {
                throw new IllegalStateException("Mixin could not read the config " + config + ": " + e.getMessage(), e);
            }
        }
    }

    private static void decorate(Map<String, String> modIds, Map<String, Integer> levels) {
        for (Config config : Mixins.getConfigs()) {
            String mod = modIds.get(config.getName());
            Integer level = levels.get(config.getName());
            if (mod != null) {
                config.getConfig().decorate(FabricUtil.KEY_MOD_ID, mod);
            }
            if (level != null) {
                config.getConfig().decorate(FabricUtil.KEY_COMPATIBILITY, level);
            }
        }
    }

    private static IMixinTransformer prepare(String sessionId, boolean first) {
        try {
            return enterDefault(sessionId, first);
        } catch (MixinError | MixinException e) {
            throw new IllegalStateException("Mixin's copy could not start its configs: " + e.getMessage(), e);
        }
    }

    private static void leaveOutExport(IMixinTransformer transformer) {
        Field extensions = CopyMixinInternals.findExtensionList();
        if (extensions == null) {
            return;
        }
        try {
            ((List<?>) extensions.get(transformer.getExtensions())).removeIf(ExtensionClassExporter.class::isInstance);
        } catch (IllegalAccessException | IllegalArgumentException | UnsupportedOperationException e) {
        }
    }

    private static void orderAsLaunched(IMixinTransformer transformer, Map<String, Integer> orders) {
        CopyMixinInternals.Order bound = CopyMixinInternals.order();
        int after = 1;
        for (int order : orders.values()) {
            after = Math.max(after, order + 1);
        }
        try {
            Object processor = CopyMixinInternals.start().processor().get(transformer);
            bound.checkSelect().invoke(processor, MixinEnvironment.getCurrentEnvironment());
            if (orders.isEmpty()) {
                return;
            }
            for (Object config : (List<?>) bound.configs().get(processor)) {
                for (Object mixin : (List<?>) bound.mixins().get(config)) {
                    Integer launched = orders.get((String) bound.className().get(mixin));
                    bound.order().setInt(mixin, launched != null ? launched : after + bound.order().getInt(mixin));
                }
            }
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof MixinError || e.getCause() instanceof MixinException) {
                throw new IllegalStateException("Mixin's copy could not start its configs: "
                        + e.getCause().getMessage(), e.getCause());
            }
            throw new IllegalStateException("Mixin's copy could not choose its configs: " + e.getCause(), e);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Mixin's copy could not order its mixins: " + e, e);
        }
    }

    private static IMixinTransformer enterDefault(String sessionId, boolean first) {
        CopyMixinInternals.Start bound = CopyMixinInternals.start();
        try {
            if (first) {
                bound.gotoPhase().invoke(null, MixinEnvironment.Phase.INIT);
                bound.gotoPhase().invoke(null, MixinEnvironment.Phase.DEFAULT);
            }
            IMixinTransformer transformer = CopyMixinService.getTransformer();
            if (transformer == null) {
                throw new IllegalStateException("Mixin's copy made no transformer");
            }
            Object processor = bound.processor().get(transformer);
            bound.sessionId().set(processor, sessionId);
            for (Object coprocessor : (List<?>) bound.coprocessors().get(processor)) {
                if (bound.accessorSessionId().getDeclaringClass().isInstance(coprocessor)) {
                    bound.accessorSessionId().set(coprocessor, sessionId);
                }
            }
            return transformer;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Mixin's copy could not be started: " + e, e);
        }
    }

    private static void setSide(String side) {
        try {
            CopyMixinInternals.start().sideName().set(MixinService.getService(), side);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Mixin's copy could not be told its side: " + e, e);
        }
    }

    @SuppressWarnings("deprecation")
    private static void setCompatibility(MixinEnvironment.CompatibilityLevel level) {
        MixinEnvironment.setCompatibilityLevel(level);
    }

    private static MixinEnvironment.CompatibilityLevel getHighestLevel() {
        int running = 44 + Runtime.version().feature();
        MixinEnvironment.CompatibilityLevel best = MixinEnvironment.CompatibilityLevel.JAVA_8;
        for (MixinEnvironment.CompatibilityLevel level : MixinEnvironment.CompatibilityLevel.values()) {
            if (level.getClassVersion() <= running && level.getClassVersion() > best.getClassVersion()) {
                best = level;
            }
        }
        return best;
    }

    @SuppressWarnings({"ReferenceEquality", "checkstyle:RegexpSinglelineJava"})
    private static void bridgeCancellers(@Nullable ClassLoader game) {
        ClassLoader own = CopyMixer.class.getClassLoader();
        try {
            Class<?> canceller = Class.forName("com.bawnorton.mixinsquared.api.MixinCanceller", true, own);
            Class<?> registrar = Class.forName("com.bawnorton.mixinsquared.canceller.MixinCancellerRegistrar", true,
                    own);
            if (game == null) {
                return;
            }
            Method ask = Class.forName("dev.moon.hotwire.fabric.rebuild.LiveCancellers", true, game)
                    .getMethod("shouldCancel", List.class, String.class);
            Object bridge = Proxy.newProxyInstance(own, new Class<?>[] {canceller}, (proxy, method, args) ->
                    switch (method.getName()) {
                        case "shouldCancel" -> ask.invoke(null, args[0], args[1]);
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> args[0] == proxy;
                        default -> "the game's cancellers";
                    });
            registrar.getMethod("register", canceller).invoke(null, bridge);
        } catch (ClassNotFoundException absent) {
            return;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("MixinSquared's cancellers could not be reached from Mixin's copy: " + e,
                    e);
        }
    }

    private static void checkRunning(@Nullable String wanted) {
        if (wanted == null) {
            return;
        }
        IGlobalPropertyService properties = MixinService.getGlobalPropertyService();
        Object stored = properties.getProperty(properties.resolveKey(SERVICE_KEY));

        Object service = stored instanceof Object[] box ? (box.length == 0 ? null : box[0]) : stored;
        String name = service == null ? "none" : service.getClass().getName();
        if (!name.startsWith(wanted)) {
            throw new IllegalStateException("Mixin's copy runs the MixinExtras of " + name + ", the game " + wanted);
        }
    }

    private static void bootExtension(String bootstrap) {
        try {
            Class.forName(bootstrap, true, CopyMixer.class.getClassLoader()).getMethod("init").invoke(null);
        } catch (ClassNotFoundException absent) {
            return;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(bootstrap + " could not be started in Mixin's copy: " + e, e);
        }
    }

    private static byte[] mix(IMixinTransformer transformer, String target) {
        byte[] original = CopyMixinService.findBytesOf(target);
        if (original == null) {
            throw new IllegalStateException("no original bytes were given for " + target);
        }
        String dotted = target.replace('/', '.');
        try {
            return transformer.transformClassBytes(dotted, dotted, original);
        } catch (MixinError | MixinException e) {
            throw new IllegalStateException("Mixin could not patch " + dotted + ": " + e.getMessage(), e);
        }
    }
}
