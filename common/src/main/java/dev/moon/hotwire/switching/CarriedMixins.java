package dev.moon.hotwire.switching;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.jar.ClassNameSet;
import dev.moon.hotwire.jar.ModClassTable;
import dev.moon.hotwire.mixin_copy.MixinClassInfo;
import dev.moon.hotwire.mixin_copy.MixinCopy;
import dev.moon.hotwire.redefine.BatchRider;
import dev.moon.hotwire.redefine.SaveHooks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CarriedMixins {
    private static final Logger LOGGER = LoggerFactory.getLogger(CarriedMixins.class);
    private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";
    private static final String OVERWRITE = "Lorg/spongepowered/asm/mixin/Overwrite;";
    private static final String INJECTION = "Lorg/spongepowered/asm/mixin/injection/";

    private static final String MIXIN_EXTRAS = "/mixinextras/injector/";

    static final String SAVES_WHILE_OFF = " (saves its mod's data while it is off)";
    private static final String VULKAN_BACKEND = "com/mojang/renderpearl/backend/vulkan/";

    private static final String VULKAN_UPLOADS = "com/mojang/blaze3d/vulkan/VulkanTransientMemory";

    private static final String OPENGL_BUFFERS = "com/mojang/renderpearl/backend/opengl/GlBuffer";

    private final Map<String, ModMixins> mods;
    private final SwitchApplier.Game game;

    private volatile @Nullable ModClassTable shipping;
    private final Map<String, List<Map.Entry<String, Integer>>> nearest = new ConcurrentHashMap<>();
    private volatile @Nullable Map<String, Set<String>> overwriters;

    private volatile @Nullable Set<String> patched;

    private final AtomicInteger forgotten = new AtomicInteger();

    CarriedMixins(Map<String, ModMixins> mods, SwitchApplier.Game game) {
        this.mods = mods;
        this.game = game;
    }

    List<String> findLost(Map<String, Set<String>> carriedNow, Map<String, Set<String>> carried,
            Map<String, byte[]> mixed, Set<String> on, Predicate<String> askedAgain, Set<String> replacing) {
        Set<String> offMixins = this.getMixinsOf(id -> !on.contains(id));
        List<String> found = new ArrayList<>();

        int[] ofOffMods = new int[1];
        new TreeMap<>(carriedNow).forEach((type, mixins) -> new TreeSet<>(mixins).forEach(mixin -> {
            if (carried.getOrDefault(type, Set.of()).contains(mixin) || isStillImplemented(mixed.get(type), mixin)) {
                return;
            }
            @Nullable String source = offMixins.contains(mixin) ? null : this.findModMaking(mixin, id -> true);
            boolean ofOff = offMixins.contains(mixin) || (source != null && !on.contains(source));
            if (ofOff && SaveHooks.isRunWhileOff(type, mixin)) {
                found.add(type + " <- " + mixin + SAVES_WHILE_OFF);
            } else if (ofOff) {
                ofOffMods[0]++;
            } else if (askedAgain.test(mixin)
                    && (isSelfContained(this.game, mixin) || this.isBornWithInterfaces(type, mixin))) {
                LOGGER.info("[Hotwire] {} drops {}, which its own plugin declined with the mods on now", type, mixin);
            } else if (!replacing.isEmpty() && this.findModMaking(mixin, on::contains) == null) {
                LOGGER.info("[Hotwire] {} drops {}, which no mod staying on makes: the update's own", type, mixin);
            } else if (this.isSkippedOnUpdate(type, mixin, replacing) && isSelfContained(this.game, mixin)) {
                LOGGER.info("[Hotwire] {} drops {}, which Mixin would not apply to the update's new class", type,
                        mixin);
            } else if (this.isNoMixin(mixin)) {
                LOGGER.info("[Hotwire] {} drops {}, an interface and not a mixin", type, mixin);
            } else if (this.isOfLiveBackendMod(mixin)) {
                LOGGER.info("[Hotwire] {} drops {}, of a mod that stays on through the switch", type, mixin);
            } else if (isGaining(type, carriedNow, carried)
                    && (isSelfContained(this.game, mixin) || this.hasMembersOf(mixin, mixed.get(type)))) {
                LOGGER.info("[Hotwire] {} drops {}, which a mod coming on takes the place of", type, mixin);
            } else {
                found.add(type + " <- " + mixin);
            }
        }));
        if (ofOffMods[0] > 0) {
            LOGGER.debug("[Hotwire] {} mixins of mods going off are dropped", ofOffMods[0]);
        }
        return found;
    }

    List<String> findSavingWhileOff(Map<String, Set<String>> carriedNow, Map<Class<?>, byte[]> originals,
            Set<String> on) {
        List<String> found = new ArrayList<>();
        originals.forEach((type, bytes) -> {
            String name = Type.getInternalName(type);
            for (String mixin : carriedNow.getOrDefault(name, Set.of())) {
                if (SaveHooks.isRunWhileOff(name, mixin) && this.isOfOffMod(mixin, on)
                        && !isStillImplemented(bytes, mixin) && BatchRider.findUnlinkable(Set.of(type)).isEmpty()) {
                    found.add(name + " <- " + mixin + SAVES_WHILE_OFF);
                }
            }
        });
        Collections.sort(found);
        return found;
    }

    private boolean isOfOffMod(String mixin, Set<String> on) {
        String owner = this.findModMaking(mixin, id -> true);
        String internal = mixin.replace('.', '/');
        return owner != null && !on.contains(owner) && this.mods.entrySet().stream()
                .noneMatch(mod -> on.contains(mod.getKey()) && mod.getValue().owns().contains(internal));
    }

    private boolean isBornWithInterfaces(String type, String mixin) {
        Class<?> running = this.game.findLoaded(type);
        byte[] bytes = running == null ? null : this.game.findOriginalBytes(mixin.replace('.', '/'));
        if (running == null || bytes == null) {
            return false;
        }
        Set<String> has = new HashSet<>();
        for (Class<?> one : running.getInterfaces()) {
            has.add(one.getName().replace('.', '/'));
        }
        List<String> given = ClassHeader.of(bytes).interfaces();
        return !given.isEmpty() && has.containsAll(given);
    }

    private boolean isNoMixin(String name) {
        String internal = name.replace('.', '/');
        if (this.game.findLoaded(internal) != null) {
            return true;
        }
        byte[] bytes = this.game.findOriginalBytes(internal);
        if (bytes == null) {
            return false;
        }
        MixinClassInfo info = MixinClassInfo.read(bytes);
        return info.types().isEmpty() && info.written().isEmpty();
    }

    private boolean isSkippedOnUpdate(String type, String mixin, Set<String> replacing) {
        String shipping = replacing.isEmpty() ? null : this.findModShipping(type);
        return shipping != null && replacing.contains(shipping) && MixinCopy.isSkippedByMixin(type, mixin);
    }

    private boolean isOfLiveBackendMod(String mixin) {
        String owner = this.findModMaking(mixin, id -> true);
        return owner != null && this.patchesLiveBackend(owner);
    }

    static boolean isBackend(String target) {
        return target.startsWith(VULKAN_BACKEND) || target.equals(VULKAN_UPLOADS) || target.startsWith(OPENGL_BUFFERS);
    }

    boolean patchesLiveBackend(String id) {
        ModMixins mixins = this.mods.get(id);
        if (mixins != null) {
            for (String target : mixins.targets()) {
                if (isBackend(target) && this.game.findLoaded(target) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isStillImplemented(byte @Nullable [] mixed, String name) {
        return mixed != null && ClassHeader.of(mixed).interfaces().contains(name.replace('.', '/'));
    }

    private static boolean isGaining(String type, Map<String, Set<String>> carriedNow,
            Map<String, Set<String>> carried) {
        for (String at = type; ; at = at.substring(0, at.lastIndexOf('$'))) {
            Set<String> gained = new HashSet<>(carried.getOrDefault(at, Set.of()));
            gained.removeAll(carriedNow.getOrDefault(at, Set.of()));
            if (!gained.isEmpty()) {
                return true;
            }
            if (at.lastIndexOf('$') <= at.lastIndexOf('/')) {
                return false;
            }
        }
    }

    static boolean isSelfContained(SwitchApplier.Game game, String mixin) {
        byte[] bytes = game.findOriginalBytes(mixin.replace('.', '/'));
        if (bytes == null) {
            return false;
        }
        ClassNode node = ClassNodes.read(bytes,
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!node.interfaces.isEmpty()) {
            return false;
        }
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_PRIVATE) == 0
                    && !isMarked(field.visibleAnnotations, field.invisibleAnnotations, SHADOW)) {
                return false;
            }
        }
        for (MethodNode method : node.methods) {
            boolean own = (method.access & Opcodes.ACC_PRIVATE) != 0 || method.name.equals("<init>")
                    || method.name.equals("<clinit>");
            if (!own && !isMarked(method.visibleAnnotations, method.invisibleAnnotations, OVERWRITE)
                    && !isMarked(method.visibleAnnotations, method.invisibleAnnotations, SHADOW)
                    && !isInjector(method)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasMembersOf(String mixin, byte @Nullable [] mixedNow) {
        byte[] bytes = this.game.findOriginalBytes(mixin.replace('.', '/'));
        if (bytes == null || mixedNow == null) {
            return false;
        }
        int skip = ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES;
        ClassNode node = ClassNodes.read(bytes, skip);
        ClassNode now = ClassNodes.read(mixedNow, skip);
        if (!now.interfaces.containsAll(node.interfaces)) {
            return false;
        }
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_PRIVATE) == 0
                    && !isMarked(field.visibleAnnotations, field.invisibleAnnotations, SHADOW)
                    && now.fields.stream().noneMatch(one -> one.name.equals(field.name)
                            && one.desc.equals(field.desc))) {
                return false;
            }
        }
        for (MethodNode method : node.methods) {
            boolean own = (method.access & Opcodes.ACC_PRIVATE) != 0 || method.name.equals("<init>")
                    || method.name.equals("<clinit>");
            if (!own && !isMarked(method.visibleAnnotations, method.invisibleAnnotations, OVERWRITE)
                    && !isMarked(method.visibleAnnotations, method.invisibleAnnotations, SHADOW)
                    && !isInjector(method)
                    && now.methods.stream().noneMatch(one -> one.name.equals(method.name)
                            && one.desc.equals(method.desc))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInjector(MethodNode method) {
        for (List<AnnotationNode> annotations : Arrays.asList(method.visibleAnnotations,
                method.invisibleAnnotations)) {
            if (annotations != null && annotations.stream().anyMatch(annotation -> annotation.desc.startsWith(INJECTION)
                    || annotation.desc.contains(MIXIN_EXTRAS))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMarked(@Nullable List<AnnotationNode> visible, @Nullable List<AnnotationNode> invisible,
            String desc) {
        return (visible != null && visible.stream().anyMatch(annotation -> annotation.desc.equals(desc)))
                || (invisible != null && invisible.stream().anyMatch(annotation -> annotation.desc.equals(desc)));
    }

    Set<String> getMixinsOf(Predicate<String> ids) {
        Set<String> names = new HashSet<>();
        this.mods.forEach((id, mixins) -> {
            if (ids.test(id)) {
                mixins.owns().forEach(name -> names.add(name.replace('/', '.')));
            }
        });
        return names;
    }

    List<String> findLeftBehind(Map<String, Set<String>> carried, Set<String> on) {
        Set<String> offMixins = this.getMixinsOf(id -> !on.contains(id));

        offMixins.removeAll(this.getMixinsOf(on::contains));
        List<String> found = new ArrayList<>();
        new TreeMap<>(carried).forEach((type, mixins) -> new TreeSet<>(mixins).stream()
                .filter(mixin -> offMixins.contains(mixin) && !this.isNoMixin(mixin)).forEach(mixin -> found.add(type + " <- " + mixin)));
        return found;
    }

    @Nullable String findModMaking(String mixin, Predicate<String> among) {
        String internal = mixin.replace('.', '/');
        String shipping = this.findModShipping(internal);
        if (shipping != null) {
            return among.test(shipping) ? shipping : null;
        }
        for (Map.Entry<String, Integer> mod : this.nearest.computeIfAbsent(internal, this::rankNearest)) {
            if (among.test(mod.getKey())) {
                return mod.getKey();
            }
        }
        return null;
    }

    private List<Map.Entry<String, Integer>> rankNearest(String internal) {
        String[] parts = internal.split("/", -1);
        List<Map.Entry<String, Integer>> ranked = new ArrayList<>();
        for (Map.Entry<String, ModMixins> mod : this.mods.entrySet()) {
            int best = 2;
            ClassNameSet owns = ClassNameSet.of(mod.getValue().owns());
            int place = owns.findPlace(internal);
            for (int near = Math.max(0, place - 1); near <= Math.min(owns.size() - 1, place); near++) {
                best = Math.max(best, countShared(parts, owns.nameAt(near).split("/", -1)));
            }
            if (best > 2) {
                ranked.add(Map.entry(mod.getKey(), best));
            }
        }
        ranked.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        return List.copyOf(ranked);
    }

    private static int countShared(String[] one, String[] other) {
        int shared = 0;
        while (shared < one.length - 1 && shared < other.length - 1 && one[shared].equals(other[shared])) {
            shared++;
        }
        return shared;
    }

    public @Nullable String findModShipping(String internalName) {
        ModClassTable known = this.shipping;
        if (known == null) {
            try {
                List<ModClassTable.Told> told = new ArrayList<>();
                for (Map.Entry<String, ModMixins> mod : this.mods.entrySet()) {
                    told.add(new ModClassTable.Told(mod.getKey(), ClassNameSet.of(mod.getValue().owns()), new int[0]));
                }
                known = ModClassTable.EMPTY.makeWith(told);
                this.shipping = known;
            } catch (ConcurrentModificationException e) {
                return null;
            }
        }
        return known.find(internalName);
    }

    public boolean isPatched(String internalName) {
        Set<String> known = this.patched;
        if (known == null) {
            int before = this.forgotten.get();
            try {
                Set<String> made = new HashSet<>();
                for (ModMixins mod : this.mods.values()) {
                    for (Set<String> targets : mod.targetsOf().values()) {
                        made.addAll(targets);
                    }
                }
                known = Set.copyOf(made);
            } catch (ConcurrentModificationException e) {
                return true;
            }
            if (this.forgotten.get() == before) {
                this.patched = known;
            }
        }
        return known.contains(internalName);
    }

    public Set<String> findOverwriters(String method) {
        Map<String, Set<String>> known = this.overwriters;
        if (known == null) {
            Map<String, Set<String>> made = new HashMap<>();
            this.mods.values().forEach(mod -> mod.overwrites().forEach((name, mixins) ->
                    made.computeIfAbsent(name, any -> new HashSet<>()).addAll(mixins)));
            known = Map.copyOf(made);
            this.overwriters = known;
        }
        return known.getOrDefault(method, Set.of());
    }

    void forget() {
        this.forgotten.incrementAndGet();
        this.shipping = null;
        this.overwriters = null;
        this.patched = null;
        this.nearest.clear();
    }

    Set<String> findOwnersOf(List<String> lost, Set<String> on) {
        return this.findOwnersAmong(lost, on::contains);
    }

    Set<String> findOwnersAmong(List<String> lost, Predicate<String> among) {
        Set<String> owners = new TreeSet<>();
        for (String entry : lost) {
            String mixin = entry.substring(entry.indexOf(" <- ") + " <- ".length()).split(" ", 2)[0];
            String owner = this.findModMaking(mixin, among);
            if (owner != null) {
                owners.add(owner);
            }
        }
        return owners;
    }
}
