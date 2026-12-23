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
import java.util.regex.Pattern;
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

    private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");

    private static final List<String> RUNS_ALWAYS = List.of("main", "client", "server", "preLaunch");

    private static final String SERVICES = "META-INF/services/";

    private static final List<String> OUTSIDE = List.of("java/", "javax/", "jdk/", "sun/", "net/minecraft/",
            "com/mojang/");

    private PatchScanner() {
    }

    static ModPatches scan(ModManifest manifest, Collection<String> entries, ModJarReader.EntryReader reader)
            throws IOException {
        ConstantPool pool = new ConstantPool();
        Set<String> owns = new TreeSet<>();
        for (String entry : entries) {
            if (entry.endsWith(".class") && !entry.startsWith("META-INF/") && !entry.endsWith("module-info.class")
                    && !entry.endsWith("package-info.class")) {
                owns.add(entry.substring(0, entry.length() - ".class".length()));
            }
        }
        Set<String> patches = new TreeSet<>();
        Set<String> hooked = new HashSet<>();
        Set<String> tied = new HashSet<>();
        List<String> missing = new ArrayList<>();
        Map<String, Set<String>> byConfig = new LinkedHashMap<>();
        Set<String> named = new HashSet<>();
        Set<String> asks = new TreeSet<>();
        boolean callbacksOnly = true;
        Set<String> rebuildOnly = new TreeSet<>();
        Set<String> fieldsSetUp = new TreeSet<>();
        Set<String> staticsSetUp = new TreeSet<>();
        Map<String, Set<String>> overwrites = new LinkedHashMap<>();
        Set<String> changed = new HashSet<>();
        for (MixinConfigRef ref : manifest.mixinConfigs()) {
            byte[] config = reader.read(ref.config());
            if (config == null) {
                missing.add(ref.config());
                continue;
            }
            Set<String> configTargets = byConfig.computeIfAbsent(ref.config(), name -> new TreeSet<>());
            List<String> listed = readMixinClasses(config);
            Refmap refmap = readRefmap(config, reader);
            boolean required = isRequired(config);
            for (String mixin : listed) {
                byte[] bytes = reader.read(mixin + ".class");
                if (bytes == null) {
                    if (required) {
                        missing.add(mixin);
                    }
                    continue;
                }
                Mixin read = read(bytes, mixin, refmap);
                callbacksOnly &= read.callbacksOnly();
                if (!read.callbacksOnly()) {
                    rebuildOnly.addAll(read.targets());
                }
                if (read.fieldsSetUp()) {
                    fieldsSetUp.addAll(read.targets());
                }
                if (read.staticsSetUp()) {
                    staticsSetUp.addAll(read.targets());
                }
                addOverwrites(read, mixin, overwrites);
                if (!read.addsOnly()) {
                    changed.addAll(read.targets());
                }
                patches.addAll(read.targets());
                configTargets.addAll(read.targets());
                (read.hook() ? hooked : tied).addAll(read.targets());
                collectNamedIfInTheGame(read, bytes, pool, named);
                collectModIds(bytes, pool, asks);
            }
            String pluginPackage = readPluginPackage(config);
            if (pluginPackage != null) {
                Set<String> known = new HashSet<>(listed);
                for (String entry : entries) {
                    String name = entry.endsWith(".class") ? entry.substring(0, entry.length() - ".class".length())
                            : "";
                    byte[] bytes = name.startsWith(pluginPackage) && !known.contains(name) ? reader.read(entry) : null;
                    if (bytes != null) {
                        Mixin added = read(bytes, name, refmap);
                        callbacksOnly &= added.callbacksOnly();
                        if (!added.callbacksOnly()) {
                            rebuildOnly.addAll(added.targets());
                        }
                        if (added.fieldsSetUp()) {
                            fieldsSetUp.addAll(added.targets());
                        }
                        if (added.staticsSetUp()) {
                            staticsSetUp.addAll(added.targets());
                        }
                        addOverwrites(added, name, overwrites);
                        if (!added.addsOnly()) {
                            changed.addAll(added.targets());
                        }
                        configTargets.addAll(added.targets());
                        collectNamedIfInTheGame(added, bytes, pool, named);
                        collectModIds(bytes, pool, asks);
                    }
                }
            }
            String plugin = readPlugin(config);
            if (plugin != null && PluginShape.isEditingClasses(plugin, type -> readOrNone(reader, type + ".class"))) {
                rebuildOnly.addAll(configTargets);
            }
        }
        hooked.removeAll(tied);

        Deque<String> reached = new ArrayDeque<>();
        named.stream().filter(owns::contains).forEach(reached::add);
        for (String key : RUNS_ALWAYS) {
            for (ModManifest.Entrypoint entrypoint : manifest.entrypoints().getOrDefault(key, List.of())) {
                String value = entrypoint.value();
                int member = value.indexOf("::");
                String type = (member < 0 ? value : value.substring(0, member)).replace('.', '/');
                if (owns.contains(type)) {
                    reached.add(type);
                }
            }
        }

        for (String entry : entries) {
            byte[] listed = entry.startsWith(SERVICES) && !entry.endsWith("/") ? reader.read(entry) : null;
            if (listed != null) {
                for (String line : new String(listed, StandardCharsets.UTF_8).lines().toList()) {
                    int comment = line.indexOf('#');
                    String type = (comment < 0 ? line : line.substring(0, comment)).strip().replace('.', '/');
                    if (owns.contains(type)) {
                        reached.add(type);
                    }
                }
            }
        }
        Set<String> read = new HashSet<>();

        Set<String> collected = new HashSet<>();
        while (!reached.isEmpty()) {
            String type = reached.poll();
            byte[] bytes = read.add(type) ? reader.read(type + ".class") : null;
            if (bytes == null) {
                continue;
            }
            Set<String> refs = new HashSet<>();
            collectNamedClasses(bytes, pool, refs);
            if (collected.add(type)) {
                collectModIds(bytes, pool, asks);
            }
            collectAsksOfFieldsRead(bytes, pool, owns, reader, asks, collected);
            for (String ref : refs) {
                if (owns.contains(ref)) {
                    if (!read.contains(ref)) {
                        reached.add(ref);
                    }
                } else {
                    named.add(ref);
                }
            }
        }
        Set<String> ownPackages = new HashSet<>();
        owns.forEach(name -> ownPackages.add(getPackageOf(name)));
        Set<String> calls = new TreeSet<>();
        named.removeAll(patches);
        byConfig.values().forEach(named::removeAll);
        named.forEach(name -> {
            String in = getPackageOf(name);
            if (!ownPackages.contains(in) && OUTSIDE.stream().noneMatch(in::startsWith)) {
                calls.add(in);
            }
        });
        CalledNames.Hashes calledNames = new CalledNames.Hashes();
        for (String type : owns) {
            byte[] bytes = reader.readPassing(type + ".class");
            if (bytes != null) {
                collectCalledNames(bytes, pool, calledNames);
            }
        }
        Set<String> addsOnly = new TreeSet<>();
        byConfig.values().forEach(addsOnly::addAll);
        addsOnly.removeAll(changed);
        return new ModPatches(owns, patches, hooked, missing, byConfig, calls, asks, callbacksOnly, rebuildOnly,
                CalledNames.of(calledNames), fieldsSetUp, overwrites, addsOnly, staticsSetUp);
    }

    private static void addOverwrites(Mixin read, String mixin, Map<String, Set<String>> into) {
        for (String target : read.targets()) {
            for (String method : read.overwrites()) {
                into.computeIfAbsent(target.replace('.', '/') + '.' + method, any -> new TreeSet<>())
                        .add(mixin.replace('/', '.'));
            }
        }
    }

    static void collectCalledNames(byte[] bytes, ConstantPool pool, CalledNames.Hashes into) {
        if (!pool.read(bytes)) {
            return;
        }
        for (int item = 1; item < pool.getCount(); item++) {
            int tag = pool.getTag(item);
            if (tag != ConstantPool.METHOD && tag != ConstantPool.INTERFACE_METHOD) {
                continue;
            }
            int owner = pool.getReference(item, 0);
            int nameAndType = pool.getReference(item, 2);
            if (pool.getTag(owner) != ConstantPool.CLASS || pool.getTag(nameAndType) != ConstantPool.NAME_AND_TYPE) {
                continue;
            }
            int ownerName = pool.getReference(owner, 0);
            int name = pool.getReference(nameAndType, 0);
            int type = pool.getReference(nameAndType, 2);
            if (pool.isAscii(ownerName) && pool.isAscii(name) && pool.isAscii(type)) {
                into.add(pool.hashText(type, pool.hashText(name, CalledNames.START)));
                long named = CalledNames.hash(pool.hashText(ownerName, CalledNames.START), '.');
                into.add(pool.hashText(type, pool.hashText(name, named)));
                continue;
            }
            String nameText = pool.getText(name);
            String typeText = pool.getText(type);
            String ownerText = pool.getText(ownerName);
            if (nameText != null && typeText != null && ownerText != null) {
                into.add(CalledNames.hash(nameText + typeText));
                into.add(CalledNames.hash(ownerText + '.' + nameText + typeText));
            }
        }
    }

    static void collectModIds(byte[] bytes, ConstantPool pool, Set<String> into) {
        if (!pool.read(bytes)) {
            return;
        }
        for (int item = 1; item < pool.getCount(); item++) {
            if (pool.getTag(item) == ConstantPool.STRING) {
                int text = pool.getReference(item, 0);
                String id = pool.isModIdShaped(text) ? pool.getText(text) : null;
                if (id != null && MOD_ID.matcher(id).matches()) {
                    into.add(id);
                }
            }
        }
    }

    private static void collectAsksOfFieldsRead(byte[] bytes, ConstantPool pool, Set<String> owns,
            ModJarReader.EntryReader entries, Set<String> into, Set<String> collected) throws IOException {
        if (!pool.read(bytes)) {
            return;
        }

        List<String> holders = new ArrayList<>();
        for (int item = 1; item < pool.getCount(); item++) {
            if (pool.getTag(item) == ConstantPool.FIELD) {
                int owner = pool.getReference(item, 0);
                String name = pool.getTag(owner) == ConstantPool.CLASS && pool.firstLook(owner)
                        ? pool.getClassName(owner) : null;
                if (name != null && owns.contains(name) && collected.add(name)) {
                    holders.add(name);
                }
            }
        }
        for (String holder : holders) {
            byte[] read = entries.read(holder + ".class");
            if (read != null) {
                collectModIds(read, pool, into);
            }
        }
    }

    private static void collectNamedIfInTheGame(Mixin mixin, byte[] bytes, ConstantPool pool, Set<String> into) {
        if (!mixin.targets().isEmpty() && mixin.targets().stream().allMatch(
                GameNames::isGameInternal)) {
            collectNamedClasses(bytes, pool, into);
        }
    }

    static void collectNamedClasses(byte[] bytes, ConstantPool pool, Set<String> into) {
        if (!pool.read(bytes)) {
            return;
        }
        for (int item = 1; item < pool.getCount(); item++) {
            int tag = pool.getTag(item);
            if (tag != ConstantPool.METHOD && tag != ConstantPool.INTERFACE_METHOD) {
                continue;
            }
            int owner = pool.getReference(item, 0);
            String name = pool.firstLook(owner) ? pool.getClassName(owner) : null;
            if (name == null) {
                continue;
            }
            if (name.startsWith("[")) {
                int element = name.lastIndexOf('[') + 1;
                if (element >= name.length() || name.charAt(element) != 'L') {
                    continue;
                }
                name = name.substring(element + 1, name.length() - 1);
            }
            into.add(name);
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
