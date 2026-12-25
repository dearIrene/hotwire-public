package dev.moon.hotwire.jar;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.classfile.Refmap;
import dev.moon.hotwire.jar.ModManifest.MixinConfigRef;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

final class PatchScanner {
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String PSEUDO = "Lorg/spongepowered/asm/mixin/Pseudo;";
    private static final String OVERWRITE = "Lorg/spongepowered/asm/mixin/Overwrite;";

    private static final Set<String> OPENERS = Set.of("Lorg/spongepowered/asm/mixin/gen/Accessor;",
            "Lorg/spongepowered/asm/mixin/gen/Invoker;");

    private static final Set<String> ADDS = Set.of("Lorg/spongepowered/asm/mixin/Shadow;",
            "Lorg/spongepowered/asm/mixin/Unique;", "Lorg/spongepowered/asm/mixin/Final;",
            "Lorg/spongepowered/asm/mixin/Mutable;", "Lorg/spongepowered/asm/mixin/gen/Accessor;",
            "Lorg/spongepowered/asm/mixin/gen/Invoker;");

    private static final String INJECTORS = "Lorg/spongepowered/asm/mixin/injection/";

    private static final Set<String> KNOWN_INJECTORS = Set.of(INJECTORS + "Inject;", INJECTORS + "ModifyArg;",
            INJECTORS + "ModifyArgs;", INJECTORS + "ModifyVariable;", INJECTORS + "ModifyConstant;",
            INJECTORS + "Redirect;");
    private static final List<String> MIXIN_ARRAYS = List.of("mixins", "client", "server");

    private static final List<String> RUNS_ALWAYS = List.of("main", "client", "server", "preLaunch");

    private static final String SERVICES = "META-INF/services/";

    private static final List<String> OUTSIDE = List.of("java/", "javax/", "jdk/", "sun/", "net/minecraft/",
            "com/mojang/");

    private final ConstantPool pool = new ConstantPool();
    private final CalledNames.Hashes calledNames = new CalledNames.Hashes();
    private final ModJarReader.EntryReader reader;

    private final List<String> own;
    private final Set<String> owns;
    private final Set<String> patches = new TreeSet<>();
    private final Set<String> hooked = new HashSet<>();
    private final Set<String> tied = new HashSet<>();
    private final List<String> missing = new ArrayList<>();
    private final Map<String, Set<String>> byConfig = new LinkedHashMap<>();
    private final Set<String> named = new HashSet<>();
    private final Set<String> asks = new TreeSet<>();
    private final Set<String> rebuildOnly = new TreeSet<>();
    private final Set<String> fieldsSetUp = new TreeSet<>();
    private final Set<String> staticsSetUp = new TreeSet<>();
    private final Map<String, Set<String>> overwrites = new LinkedHashMap<>();
    private final Set<String> changed = new HashSet<>();

    private final Set<String> walked = new HashSet<>();
    private boolean callbacksOnly = true;

    private PatchScanner(List<String> own, ModJarReader.EntryReader reader) {
        this.own = own;
        this.owns = new HashSet<>(own);
        this.reader = reader;
    }

    static ModPatches scan(ModManifest manifest, Collection<String> entries, ModJarReader.EntryReader reader)
            throws IOException {
        return new PatchScanner(findOwn(entries), reader).scan(manifest, entries);
    }

    private static List<String> findOwn(Collection<String> entries) {
        List<String> own = new ArrayList<>();
        for (String entry : entries) {
            if (entry.endsWith(".class") && !entry.startsWith("META-INF/") && !entry.endsWith("module-info.class")
                    && !entry.endsWith("package-info.class")) {
                own.add(entry.substring(0, entry.length() - ".class".length()));
            }
        }
        return own;
    }

    private ModPatches scan(ModManifest manifest, Collection<String> entries) throws IOException {
        for (MixinConfigRef ref : manifest.mixinConfigs()) {
            this.readConfig(ref.config(), entries);
        }
        this.hooked.removeAll(this.tied);
        Set<String> calls = this.findCalls(this.walkCalls(this.findStarted(manifest, entries)));
        Set<String> addsOnly = new TreeSet<>();
        this.byConfig.values().forEach(addsOnly::addAll);
        addsOnly.removeAll(this.changed);
        return new ModPatches(ClassNameSet.of(this.own), this.patches, this.hooked, this.missing, this.byConfig, calls,
                this.asks, this.callbacksOnly, this.rebuildOnly, CalledNames.of(this.calledNames), this.fieldsSetUp,
                this.overwrites, addsOnly, this.staticsSetUp);
    }

    private void readConfig(String named, Collection<String> entries) throws IOException {
        byte[] config = this.reader.read(named);
        if (config == null) {
            this.missing.add(named);
            return;
        }
        Set<String> configTargets = this.byConfig.computeIfAbsent(named, name -> new TreeSet<>());
        List<String> listed = readMixinClasses(config);
        Refmap refmap = readRefmap(config, this.reader);
        for (String mixin : listed) {
            byte[] bytes = this.reader.read(mixin + ".class");
            if (bytes != null) {
                Mixin read = this.addMixin(bytes, mixin, refmap, configTargets);
                this.patches.addAll(read.targets());
                (read.hook() ? this.hooked : this.tied).addAll(read.targets());
            } else if (isRequired(config)) {
                this.missing.add(mixin);
            }
        }
        String pluginPackage = readPluginPackage(config);
        if (pluginPackage != null) {
            List<String> more = findIn(entries, pluginPackage);
            more.removeAll(new HashSet<>(listed));
            for (String name : more) {
                byte[] bytes = this.reader.read(name + ".class");
                if (bytes != null) {
                    this.addMixin(bytes, name, refmap, configTargets);
                }
            }
        }
        String plugin = readPlugin(config);
        if (plugin != null && PluginShape.isEditingClasses(plugin, type -> readOrNone(this.reader, type + ".class"))) {
            this.rebuildOnly.addAll(configTargets);
        }
    }

    private static List<String> findIn(Collection<String> entries, String prefix) {
        List<String> found = new ArrayList<>();
        for (String entry : entries) {
            if (entry.startsWith(prefix) && entry.endsWith(".class")) {
                found.add(entry.substring(0, entry.length() - ".class".length()));
            }
        }
        return found;
    }

    private Mixin addMixin(byte[] bytes, String name, Refmap refmap, Set<String> configTargets) {
        Mixin read = read(bytes, name, refmap);
        this.callbacksOnly &= read.callbacksOnly();
        if (!read.callbacksOnly()) {
            this.rebuildOnly.addAll(read.targets());
        }
        if (read.fieldsSetUp()) {
            this.fieldsSetUp.addAll(read.targets());
        }
        if (read.staticsSetUp()) {
            this.staticsSetUp.addAll(read.targets());
        }
        addOverwrites(read, name, this.overwrites);
        if (!read.addsOnly()) {
            this.changed.addAll(read.targets());
        }
        configTargets.addAll(read.targets());
        boolean inTheGame = !read.targets().isEmpty() && read.targets().stream().allMatch(GameNames::isGameInternal);
        collect(bytes, this.pool, this.owns.contains(name) && this.walked.add(name) ? this.calledNames : null,
                inTheGame ? this.named : null, null, this.asks);
        return read;
    }

    private Deque<String> findStarted(ModManifest manifest, Collection<String> entries) throws IOException {
        Deque<String> reached = new ArrayDeque<>();
        this.named.stream().filter(this.owns::contains).forEach(reached::add);
        for (String key : RUNS_ALWAYS) {
            for (ModManifest.Entrypoint entrypoint : manifest.entrypoints().getOrDefault(key, List.of())) {
                String value = entrypoint.value();
                int member = value.indexOf("::");
                String type = (member < 0 ? value : value.substring(0, member)).replace('.', '/');
                if (this.owns.contains(type)) {
                    reached.add(type);
                }
            }
        }

        for (String entry : findServices(entries)) {
            byte[] listed = this.reader.read(entry);
            if (listed != null) {
                for (String line : new String(listed, StandardCharsets.UTF_8).lines().toList()) {
                    int comment = line.indexOf('#');
                    String type = (comment < 0 ? line : line.substring(0, comment)).strip().replace('.', '/');
                    if (this.owns.contains(type)) {
                        reached.add(type);
                    }
                }
            }
        }
        return reached;
    }

    private static List<String> findServices(Collection<String> entries) {
        List<String> found = new ArrayList<>();
        for (String entry : entries) {
            if (entry.startsWith(SERVICES) && !entry.endsWith("/")) {
                found.add(entry);
            }
        }
        return found;
    }

    private Set<String> walkCalls(Deque<String> reached) throws IOException {
        Set<String> read = new HashSet<>();
        Set<String> fieldOwners = new HashSet<>();
        Set<String> refs = new HashSet<>();
        while (!reached.isEmpty()) {
            String type = reached.poll();
            if (read.add(type)) {
                this.walk(type, refs, fieldOwners, this.asks);
                for (String ref : refs) {
                    if (!this.owns.contains(ref)) {
                        this.named.add(ref);
                    } else if (!read.contains(ref)) {
                        reached.add(ref);
                    }
                }
                refs.clear();
            }
        }
        for (String type : this.own) {
            if (!this.walked.contains(type)) {
                this.walk(type, null, null, fieldOwners.contains(type) ? this.asks : null);
            }
        }
        return this.named;
    }

    private void walk(String type, @Nullable Set<String> refs, @Nullable Set<String> fieldOwners,
            @Nullable Set<String> ids) throws IOException {
        byte[] bytes = this.reader.readPassing(type + ".class");
        if (bytes != null) {
            collect(bytes, this.pool, this.walked.add(type) ? this.calledNames : null, refs, fieldOwners, ids);
        }
    }

    private Set<String> findCalls(Set<String> outside) {
        Set<String> ownPackages = new HashSet<>();
        this.owns.forEach(name -> ownPackages.add(getPackageOf(name)));
        Set<String> calls = new TreeSet<>();
        outside.removeAll(this.patches);
        this.byConfig.values().forEach(outside::removeAll);
        outside.forEach(name -> {
            String in = getPackageOf(name);
            if (!ownPackages.contains(in) && OUTSIDE.stream().noneMatch(in::startsWith)) {
                calls.add(in);
            }
        });
        return calls;
    }

    private static void addOverwrites(Mixin read, String mixin, Map<String, Set<String>> into) {
        for (String target : read.targets()) {
            for (String method : read.overwrites()) {
                into.computeIfAbsent(target.replace('.', '/') + '.' + method, any -> new TreeSet<>())
                        .add(mixin.replace('/', '.'));
            }
        }
    }

    static void collect(byte[] bytes, ConstantPool pool, CalledNames.@Nullable Hashes called,
            @Nullable Set<String> named, @Nullable Set<String> fieldOwners, @Nullable Set<String> ids) {
        if (!pool.read(bytes)) {
            return;
        }
        for (int item = 1; item < pool.getCount(); item++) {
            switch (pool.getTag(item)) {
                case ConstantPool.METHOD, ConstantPool.INTERFACE_METHOD -> collectMethod(pool, item, called, named);
                case ConstantPool.FIELD -> {
                    int owner = pool.getReference(item, 0);
                    String type = fieldOwners != null && pool.firstLook(owner, 1) ? pool.getClassName(owner) : null;
                    if (fieldOwners != null && type != null) {
                        fieldOwners.add(type);
                    }
                }
                case ConstantPool.STRING -> {
                    int text = pool.getReference(item, 0);
                    if (ids != null && pool.isModIdShaped(text)) {
                        ids.add(pool.getText(text));
                    }
                }
                default -> {
                }
            }
        }
    }

    private static void collectMethod(ConstantPool pool, int item, CalledNames.@Nullable Hashes called,
            @Nullable Set<String> named) {
        int owner = pool.getReference(item, 0);
        if (pool.getTag(owner) != ConstantPool.CLASS) {
            return;
        }
        if (called != null) {
            int nameAndType = pool.getReference(item, 2);
            int ownerName = pool.getReference(owner, 0);
            int name = pool.getReference(nameAndType, 0);
            int type = pool.getReference(nameAndType, 2);
            if (pool.getTag(nameAndType) == ConstantPool.NAME_AND_TYPE && pool.getTag(ownerName) == ConstantPool.UTF8
                    && pool.getTag(name) == ConstantPool.UTF8 && pool.getTag(type) == ConstantPool.UTF8) {
                int method = pool.hash(name, type);
                called.add(method);
                called.add(CalledNames.hashOn(pool.hash(ownerName, 0), method));
            }
        }
        String type = named != null && pool.firstLook(owner, 2) ? pool.getClassName(owner) : null;
        if (type != null && type.startsWith("[")) {
            int element = type.lastIndexOf('[') + 1;
            type = element < type.length() && type.charAt(element) == 'L'
                    ? type.substring(element + 1, type.length() - 1) : null;
        }
        if (named != null && type != null) {
            named.add(type);
        }
    }

    private static String getPackageOf(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    static List<PluginQuestions> readPluginQuestions(Path jar, ModManifest manifest) throws IOException {
        List<PluginQuestions> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipBudget budget = new ZipBudget();
            ModJarReader.EntryReader reader = entry -> {
                ZipEntry found = zip.getEntry(entry);
                if (found == null) {
                    return null;
                }
                try (InputStream in = zip.getInputStream(found)) {
                    return budget.read(in);
                }
            };
            List<String> names = zip.stream().map(ZipEntry::getName).toList();
            for (MixinConfigRef ref : manifest.mixinConfigs()) {
                byte[] config = ref.environment() == ModManifest.Environment.SERVER ? null : reader.read(ref.config());
                if (config == null) {
                    continue;
                }
                JsonObject root = parseObject(config);
                if (root == null || !isText(root.get("plugin")) || !isText(root.get("package"))) {
                    continue;
                }
                String pkg = root.get("package").getAsString();
                String prefix = pkg.replace('.', '/') + "/";
                List<String> listed = new ArrayList<>();
                for (String key : List.of("mixins", "client")) {
                    JsonElement array = root.get(key);
                    if (array != null && array.isJsonArray()) {
                        array.getAsJsonArray().forEach(entry -> {
                            if (isText(entry) && !entry.getAsString().isBlank()) {
                                listed.add(pkg + "." + entry.getAsString());
                            }
                        });
                    }
                }
                Refmap refmap = readRefmap(config, reader);
                Map<String, Set<String>> targets = new LinkedHashMap<>();
                for (String name : names) {
                    byte[] bytes = name.startsWith(prefix) && name.endsWith(".class") ? reader.read(name) : null;
                    if (bytes != null) {
                        String internal = name.substring(0, name.length() - ".class".length());
                        Set<String> patched = new TreeSet<>();
                        for (String target : read(bytes, internal, refmap).targets()) {
                            patched.add(target.replace('/', '.'));
                        }
                        if (!patched.isEmpty()) {
                            targets.put(internal.replace('/', '.'), patched);
                        }
                    }
                }
                out.add(new PluginQuestions(ref.config(), root.get("plugin").getAsString(), pkg, !root.has("refmap"),
                        listed, targets));
            }
        }
        return out;
    }

    private static @Nullable JsonObject parseObject(byte[] json) {
        try {
            JsonElement parsed = JsonParser.parseString(new String(json, StandardCharsets.UTF_8));
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static boolean isText(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive();
    }

    private static byte @Nullable [] readOrNone(ModJarReader.EntryReader reader, String entry) {
        try {
            return reader.read(entry);
        } catch (IOException e) {
            return null;
        }
    }

    private static Refmap readRefmap(byte[] config, ModJarReader.EntryReader reader) throws IOException {
        JsonObject root = parseObject(config);
        return root != null && isText(root.get("refmap")) ? new Refmap(reader.read(root.get("refmap").getAsString()))
                : Refmap.NONE;
    }

    private static @Nullable String readPlugin(byte[] config) {
        JsonObject root = parseObject(config);
        return root != null && isText(root.get("plugin")) ? root.get("plugin").getAsString() : null;
    }

    private static @Nullable String readPluginPackage(byte[] config) {
        JsonObject root = parseObject(config);
        if (root == null || !isText(root.get("plugin")) || !isText(root.get("package"))) {
            return null;
        }
        return root.get("package").getAsString().replace('.', '/') + "/";
    }

    private static boolean isRequired(byte[] config) {
        JsonObject root = parseObject(config);
        JsonElement required = root == null ? null : root.get("required");
        return required != null && required.isJsonPrimitive() && required.getAsJsonPrimitive().isBoolean()
                && required.getAsBoolean();
    }

    private static List<String> readMixinClasses(byte[] config) {
        JsonObject root = parseObject(config);
        if (root == null || !isText(root.get("package"))) {
            return List.of();
        }
        String prefix = root.get("package").getAsString().replace('.', '/') + "/";
        List<String> out = new ArrayList<>();
        for (String key : MIXIN_ARRAYS) {
            JsonElement array = root.get(key);
            if (array != null && array.isJsonArray()) {
                array.getAsJsonArray().forEach(entry -> {
                    if (entry.isJsonPrimitive() && !entry.getAsString().isBlank()) {
                        out.add(prefix + entry.getAsString().replace('.', '/'));
                    }
                });
            }
        }
        return out;
    }

    private record Mixin(Set<String> targets, boolean hook, boolean callbacksOnly, boolean fieldsSetUp,
            boolean staticsSetUp, Set<String> overwrites, boolean addsOnly) {
    }

    private static Mixin read(byte[] bytes, String mixin, Refmap refmap) {
        Set<String> targets = new TreeSet<>();
        boolean[] pseudo = {false};
        boolean[] opens = {false};
        boolean[] beyondCallbacks = {false};
        boolean[] ownInstanceField = {false};
        boolean[] changes = {false};
        boolean[] staticsSetUp = {false};
        Set<String> overwrites = new TreeSet<>();
        ClassReader reader = new ClassReader(bytes);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (PSEUDO.equals(descriptor)) {
                    pseudo[0] = true;
                }
                return MIXIN.equals(descriptor) ? new Targets(targets, written -> refmap.getTarget(mixin, written))
                        : null;
            }

            @Override
            public @Nullable FieldVisitor visitField(int access, String name, String descriptor,
                    @Nullable String signature, @Nullable Object value) {
                ownInstanceField[0] |= (access & Opcodes.ACC_STATIC) == 0;
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                    String @Nullable [] exceptions) {
                staticsSetUp[0] |= name.equals("<clinit>");
                boolean[] adds = {false};
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public @Nullable AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        opens[0] |= OPENERS.contains(annotation);
                        if (OVERWRITE.equals(annotation)) {
                            overwrites.add(name + descriptor);
                        }
                        beyondCallbacks[0] |= annotation.startsWith(INJECTORS)
                                && !KNOWN_INJECTORS.contains(annotation);
                        adds[0] |= ADDS.contains(annotation);
                        if (ADDS.contains(annotation) || !annotation.toLowerCase(Locale.ROOT).contains("mixin")) {
                            return null;
                        }
                        adds[0] = true;
                        return new Methods(() -> changes[0] = true);
                    }

                    @Override
                    public void visitEnd() {
                        changes[0] |= !adds[0] && !name.startsWith("<")
                                && (access & Opcodes.ACC_SYNTHETIC) == 0 && name.indexOf('$') < 0;
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        boolean fieldsSetUp = ownInstanceField[0] && setsOwnField(reader, mixin);
        return new Mixin(targets, pseudo[0] && reader.getInterfaces().length == 0 && !opens[0], !beyondCallbacks[0],
                fieldsSetUp, staticsSetUp[0], overwrites, !changes[0] && !fieldsSetUp);
    }

    private static boolean setsOwnField(ClassReader reader, String mixin) {
        boolean[] sets = {false};
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                if (!name.equals("<init>")) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                        sets[0] |= opcode == Opcodes.PUTFIELD && owner.equals(mixin);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return sets[0];
    }

    private static final class Methods extends AnnotationVisitor {
        private final Runnable changes;
        private boolean inSetupAlone;

        Methods(Runnable changes) {
            super(Opcodes.ASM9);
            this.changes = changes;
        }

        @Override
        public @Nullable AnnotationVisitor visitArray(String name) {
            if (!"method".equals(name)) {
                return null;
            }
            this.inSetupAlone = true;
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(@Nullable String unnamed, Object value) {
                    Methods.this.inSetupAlone &= value instanceof String method && method.contains("<clinit>");
                }
            };
        }

        @Override
        public void visitEnd() {
            if (!this.inSetupAlone) {
                this.changes.run();
            }
        }
    }

    private static final class Targets extends AnnotationVisitor {
        private final Set<String> into;
        private final UnaryOperator<String> named;

        Targets(Set<String> into, UnaryOperator<String> named) {
            super(Opcodes.ASM9);
            this.into = into;
            this.named = named;
        }

        @Override
        public @Nullable AnnotationVisitor visitArray(String name) {
            return "value".equals(name) || "targets".equals(name) ? this : null;
        }

        @Override
        public void visit(@Nullable String name, Object value) {
            if (value instanceof Type type) {
                this.into.add(type.getInternalName());
            } else if (value instanceof String target && !target.isBlank()) {
                this.into.add(this.named.apply(target));
            }
        }
    }
}
