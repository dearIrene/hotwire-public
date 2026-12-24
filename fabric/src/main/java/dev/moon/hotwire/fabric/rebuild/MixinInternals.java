package dev.moon.hotwire.fabric.rebuild;

import dev.moon.hotwire.classfile.MixinTargets;
import dev.moon.hotwire.jvm.PrivateField;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.rebuild.LaunchedExtras;
import dev.moon.hotwire.rebuild.TransformerChain;
import dev.moon.hotwire.redefine.Tripwire;
import dev.moon.hotwire.report.Causes;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.ArgsClassGenerator;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.throwables.InvalidMixinException;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.ISyntheticClassInfo;
import org.spongepowered.asm.service.MixinService;

public final class MixinInternals {
    private static final Pattern NAMED_MIXIN = Pattern.compile("([\\w.-]+\\.json):([\\w.$]+) from mod ");

    public static @Nullable String findUnappliedOwner(Throwable thrown) {
        IMixinInfo mixin = findUnapplied(thrown);
        return mixin != null && mixin.getConfig().hasDecoration(FabricUtil.KEY_MOD_ID)
                ? mixin.getConfig().getDecoration(FabricUtil.KEY_MOD_ID) : null;
    }

    public static boolean dropUnapplied(Throwable thrown) {
        IMixinInfo mixin = findUnapplied(thrown);
        if (mixin == null) {
            return false;
        }
        Object config = mixin.getConfig();
        Map<?, ?> targets = PrivateField.of(config.getClass(), "mixinMapping").get(config, Map.class);
        boolean dropped = false;
        for (Object mixins : targets.values()) {
            dropped |= mixins instanceof List<?> list && list.remove(mixin);
        }
        return dropped;
    }

    private static @Nullable IMixinInfo findUnapplied(Throwable thrown) {
        for (Throwable at : Causes.list(thrown)) {
            if (at instanceof InvalidMixinException invalid && invalid.getMixin() != null) {
                return invalid.getMixin();
            }
        }
        for (Throwable at : Causes.list(thrown)) {
            if (!at.getClass().getName().startsWith("org.spongepowered.")) {
                continue;
            }
            Matcher named = NAMED_MIXIN.matcher(String.valueOf(at.getMessage()));
            if (named.find()) {
                return findLiveMixin(named.group(1), named.group(2));
            }
        }
        return null;
    }

    private static @Nullable IMixinInfo findLiveMixin(String config, String name) {
        try {
            for (IMixinConfig live : findLiveConfigs()) {
                if (!live.getName().equals(config)) {
                    continue;
                }
                Map<?, ?> targets = PrivateField.of(live.getClass(), "mixinMapping").get(live, Map.class);
                for (Object mixins : targets.values()) {
                    IMixinInfo found = mixins instanceof List<?> list ? findNamed(list, name) : null;
                    if (found != null) {
                        return found;
                    }
                }
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[Hotwire] the mixin {} of {} could not be looked for in the game's Mixin", name, config, e);
        }
        return null;
    }

    private static @Nullable IMixinInfo findNamed(List<?> mixins, String name) {
        for (Object one : mixins) {
            if (one instanceof IMixinInfo info && (info.getName().equals(name)
                    || info.getClassName().endsWith("." + name))) {
                return info;
            }
        }
        return null;
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(MixinInternals.class);

    private static volatile @Nullable Object boundProcessor;
    private static volatile @Nullable Object boundTransformer;

    public static List<IMixinConfig> findLiveConfigs() {
        List<IMixinConfig> live = new ArrayList<>();
        try {
            Object processor = boundProcessor;
            if (processor == null) {
                Object transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
                Object mixins = unwrap(Objects.requireNonNull(transformer));
                processor = PrivateField.of(mixins.getClass(), "processor").get(mixins, Object.class);
            }
            for (Object config : PrivateField.of(processor.getClass(), "configs").get(processor, List.class)) {
                if (config instanceof IMixinConfig made) {
                    live.add(made);
                }
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[Hotwire] the configs of the game's Mixin could not be read", e);
        }
        return live;
    }

    public static Runnable dropMixinsOf(Set<String> configs) {
        List<Runnable> back = new ArrayList<>();
        try {
            for (IMixinConfig live : findLiveConfigs()) {
                if (!configs.contains(live.getName())) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<Object, Object> targets = PrivateField.of(live.getClass(), "mixinMapping").get(live, Map.class);
                for (Map.Entry<Object, Object> entry : targets.entrySet()) {
                    Object old = entry.getValue();
                    entry.setValue(new ArrayList<>());
                    back.add(() -> entry.setValue(old));
                }
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[Hotwire] the mixins of {} could not be taken out of the game's Mixin", configs, e);
        }
        LOGGER.info("[Hotwire] the game's Mixin holds no mixin of {} for {} classes now", configs, back.size());
        return () -> back.forEach(Runnable::run);
    }

    private final String sessionId;
    private final List<String> configs;
    private final Object argsGenerator;
    private final IMixinInfo anyMixin;

    private final Object generated;

    private final Object processor;

    private final Map<String, String> modIdOf;
    private final Map<String, Integer> levelOf;

    private final Map<String, Integer> orderOf;

    private final Map<String, List<String>> aimedAlso;

    private MixinInternals(String sessionId, List<String> configs, Map<String, String> modIdOf,
            Map<String, Integer> levelOf, Map<String, Integer> orderOf,
            Map<String, List<String>> aimedAlso, Object argsGenerator, IMixinInfo anyMixin, Object generated,
            Object processor) {
        this.sessionId = sessionId;
        this.generated = generated;
        this.processor = processor;
        this.argsGenerator = argsGenerator;
        this.anyMixin = anyMixin;
        this.configs = List.copyOf(configs);
        this.modIdOf = Map.copyOf(modIdOf);
        this.levelOf = Map.copyOf(levelOf);
        this.orderOf = Map.copyOf(orderOf);
        this.aimedAlso = Map.copyOf(aimedAlso);
    }

    public static MixinInternals bind() {
        Object transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
        if (transformer == null) {
            throw new IllegalStateException("[Hotwire] the game's Mixin has no active transformer");
        }
        Object mixins = unwrap(transformer);
        Object processor = PrivateField.of(mixins.getClass(), "processor").get(mixins, Object.class);
        boundProcessor = processor;
        boundTransformer = mixins;
        String session = PrivateField.of(processor.getClass(), "sessionId").get(processor, String.class);
        List<String> names = new ArrayList<>();
        Map<String, String> modIdOf = new HashMap<>();
        Map<String, Integer> levelOf = new HashMap<>();
        Map<String, Integer> orderOf = new HashMap<>();
        Map<String, List<String>> aimedAlso = new HashMap<>();
        List<?> configs = PrivateField.of(processor.getClass(), "configs").get(processor, List.class);
        for (Object config : configs) {
            for (Object mixin : PrivateField.of(Objects.requireNonNull(config).getClass(), "mixins")
                    .get(config, List.class)) {
                if (mixin instanceof IMixinInfo made) {
                    orderOf.put(made.getClassName(), PrivateField.of(mixin.getClass(), "order")
                            .get(mixin, Integer.class));
                    List<String> more = findAimedAlso(made);
                    if (!more.isEmpty()) {
                        aimedAlso.put(made.getClassName().replace('.', '/'), more);
                        LOGGER.info("[Hotwire] {} is aimed at {} classes its annotation does not name: {}",
                                made.getClassName(), more.size(), more);
                    }
                }
            }
            if (config instanceof IMixinConfig mixinConfig) {
                names.add(mixinConfig.getName());
                if (mixinConfig.hasDecoration(FabricUtil.KEY_MOD_ID)) {
                    modIdOf.put(mixinConfig.getName(), mixinConfig.getDecoration(FabricUtil.KEY_MOD_ID));
                }
                if (mixinConfig.hasDecoration(FabricUtil.KEY_COMPATIBILITY)) {
                    levelOf.put(mixinConfig.getName(), mixinConfig.getDecoration(FabricUtil.KEY_COMPATIBILITY));
                }
            }
        }
        Object generated = PrivateField.of(mixins.getClass(), "syntheticClassRegistry").get(mixins, Object.class);
        return new MixinInternals(session, names, modIdOf, levelOf, orderOf, aimedAlso,
                findArgsGenerator(mixins), findAnyMixin(configs), generated, processor);
    }

    private static List<String> findAimedAlso(IMixinInfo mixin) {
        List<String> all = mixin.getTargetClasses();
        List<?> declared = PrivateField.of(mixin.getClass(), "declaredTargets").get(mixin, List.class);
        if (all.size() <= declared.size()) {
            return List.of();
        }
        Set<String> more = new TreeSet<>();
        all.forEach(name -> more.add(name.replace('/', '.')));
        for (Object one : declared) {
            String name = PrivateField.of(Objects.requireNonNull(one).getClass(), "name").get(one, String.class);
            more.remove(name.replace('/', '.'));
        }

        Object type = PrivateField.of(mixin.getClass(), "type").get(mixin, Object.class);
        boolean interfaces = PrivateField.of(type.getClass().getSuperclass(), "targetMustBeInterface")
                .get(type, Boolean.class);
        more.removeIf(name -> {
            ClassInfo target = ClassInfo.forName(name);
            return target != null && target.isInterface() != interfaces;
        });
        return List.copyOf(more);
    }

    public byte[] withAimedAlso(String internal, byte[] bytes) {
        List<String> more = this.aimedAlso.get(internal);
        return more == null ? bytes : MixinTargets.add(bytes, more);
    }

    private static Object findArgsGenerator(Object transformer) {
        try {
            Object extensions = PrivateField.of(transformer.getClass(), "extensions").get(transformer, Object.class);
            Field generators = extensions.getClass().getDeclaredField("generators");
            generators.setAccessible(true);
            for (Object generator : (List<?>) generators.get(extensions)) {
                if (generator instanceof ArgsClassGenerator) {
                    return generator;
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("[Hotwire] Mixin's generators cannot be read: " + e, e);
        }
        throw new IllegalStateException("[Hotwire] Mixin has no Args class generator");
    }

    static Set<String> findModExtensions() {
        Object transformer = boundTransformer;
        if (transformer == null) {
            return Set.of();
        }
        Set<String> found = new TreeSet<>();
        try {
            Object extensions = PrivateField.of(transformer.getClass(), "extensions").get(transformer, Object.class);
            List<?> held = PrivateField.of(extensions.getClass(), "extensions").get(extensions, List.class);
            for (Object one : held.toArray()) {
                String name = one.getClass().getName();
                if (!name.startsWith("org.spongepowered.") && LaunchedExtras.packageOf(name) == null
                        && !name.startsWith("com.bawnorton.mixinsquared.")) {
                    found.add(name);
                }
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[Hotwire] the extensions of the game's Mixin could not be read", e);
        }
        return found;
    }

    private static IMixinInfo findAnyMixin(List<?> configs) {
        for (Object config : configs) {
            List<?> mixins = PrivateField.of(Objects.requireNonNull(config).getClass(), "mixins")
                    .get(config, List.class);
            if (!mixins.isEmpty() && mixins.getFirst() instanceof IMixinInfo mixin) {
                return mixin;
            }
        }
        throw new IllegalStateException("[Hotwire] the game's Mixin has no mixins");
    }

    public String getArgsClassFor(String shape) {
        return ((ArgsClassGenerator) this.argsGenerator).getArgsClass(shape, this.anyMixin).getName()
                .replace('.', '/');
    }

    public Object getProcessor() {
        return this.processor;
    }

    public List<Object> getConfigObjects() {
        List<?> all = PrivateField.of(this.processor.getClass(), "configs").get(this.processor, List.class);
        return new ArrayList<>(all);
    }

    @SuppressWarnings("ReferenceEquality")
    public byte @Nullable [] findMadeClass(String internal) {
        String name = internal.replace('/', '.');
        IMixinService own = MixinService.getService();
        for (Object config : this.getConfigObjects()) {
            if (!(config instanceof IMixinConfig made) || made.getMixinPackage().isEmpty()
                    || !name.startsWith(made.getMixinPackage())
                    || !(PrivateField.of(config.getClass(), "service").get(config, Object.class)
                    instanceof IMixinService given) || given == own) {
                continue;
            }

            boolean before = Tripwire.markHotwireWork(true);
            try {
                ClassNode node = given.getBytecodeProvider().getClassNode(name, false);
                ClassWriter writer = new ClassWriter(0);
                node.accept(writer);
                return writer.toByteArray();
            } catch (ClassNotFoundException | IOException e) {
            } finally {
                Tripwire.markHotwireWork(before);
            }
        }
        return null;
    }

    public List<String> getGeneratedBy(String mod) {
        Map<?, ?> classes = PrivateField.of(this.generated.getClass(), "classes").get(this.generated, Map.class);
        List<?> all = List.of();
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                all = new ArrayList<>(classes.values());
                break;
            } catch (ConcurrentModificationException e) {
            }
        }
        List<String> names = new ArrayList<>();
        for (Object info : all) {
            if (info instanceof ISyntheticClassInfo synthetic && synthetic.isLoaded() && synthetic.getMixin() != null
                    && mod.equals(this.modIdOf.get(synthetic.getMixin().getConfig().getName()))) {
                names.add(synthetic.getClassName());
            }
        }
        return names;
    }

    private static Object unwrap(Object transformer) {
        Object current = transformer;
        for (int depth = 0; depth < 4; depth++) {
            if (TransformerChain.isMixins(current)) {
                return current;
            }
            Object inner = findInnerTransformer(current);
            if (inner == null) {
                break;
            }
            current = inner;
        }
        throw new IllegalStateException("[Hotwire] Mixin's transformer is not inside " + transformer.getClass().getName(
                ));
    }

    private static @Nullable Object findInnerTransformer(Object wrapper) {
        Field field = TransformerChain.findInnerField(wrapper);
        return field == null ? null : PrivateField.of(field.getDeclaringClass(), field.getName()).get(wrapper,
                Object.class);
    }

    @Nullable String findObfuscationContext() {
        return MixinEnvironment.getDefaultEnvironment().getObfuscationContext();
    }

    String getSessionId() {
        return this.sessionId;
    }

    MixinCopy.Decorations getDecorations() {
        return new MixinCopy.Decorations(this.modIdOf, this.levelOf, this.orderOf);
    }

    public List<String> getConfigs() {
        return this.configs;
    }
}
