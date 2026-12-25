package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassHeader;
import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.MixinUid;
import dev.moon.hotwire.seam.Games;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ChangedStatics {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChangedStatics.class);
    private static final String PREFIX = "hotwire$passedStatic$";

    private static final String FRESH_PREFIX = "hotwire$freshStatic$";

    private static final String INNER_PREFIX = "hotwire$innerStatic$";

    private static final Map<String, String> SLICES = new ConcurrentHashMap<>();
    private static final int SLICE_SAID = 300;

    private static final Pattern MERGED = Pattern.compile("^[A-Za-z]+\\$" + MixinUid.PATTERN + "\\$");

    private ChangedStatics() {
    }

    static String makeKey(String member) {
        return MERGED.matcher(member).replaceFirst("");
    }

    static Map<String, String> add(ClassNode now, Set<String> fresh) {
        Map<String, String> recomputed = new LinkedHashMap<>();
        Set<String> stored = new HashSet<>();
        for (MethodNode method : now.methods) {
            if (!method.name.equals("<clinit>")) {
                continue;
            }
            boolean after = false;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(now.name)
                        && fresh.contains(makeKey(call.name) + call.desc)) {
                    after = true;
                } else if (after && insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                        && put.owner.equals(now.name)) {
                    stored.add(put.name + put.desc);
                    after = false;
                }
            }
        }
        if (stored.isEmpty()) {
            return recomputed;
        }
        findSlices(now, stored).forEach((field, slice) -> {
            if (!callsAny(slice, now.name, fresh)) {
                return;
            }
            AbstractInsnNode store = slice.getLast();
            if (!(store instanceof FieldInsnNode put) || put.getOpcode() != Opcodes.PUTSTATIC) {
                return;
            }
            SLICES.put(now.name + "." + put.name, describeSlice("init", now, null, slice));
            addInner(now, put, slice);
            addMaking(now, put, slice);
            recomputed.put(put.name, put.desc);
        });
        return recomputed;
    }

    static Map<String, String> addSwitched(ClassNode now, ClassNode running, Set<String> again) {
        Map<String, String> recomputed = addAfterMembersOnlyIn(running, now, now, true, Set.of());
        recomputed.putAll(addAfterMembersOnlyIn(now, running, now, false, again));
        if (!findSetupHandlerMods(now).equals(findSetupHandlerMods(running))) {
            addEmptied(now, recomputed);
        }

        if (Games.isStarted() && Games.getNow().getTables().isPacketList(now.name)) {
            addPacketLists(now, running, recomputed);
        }
        return recomputed;
    }

    private static void addPacketLists(ClassNode now, ClassNode running, Map<String, String> recomputed) {
        Map<String, Set<String>> hooks = findHooks(now);
        Map<String, Set<String>> had = findHooks(running);
        Set<String> made = new HashSet<>();
        now.methods.forEach(method -> made.add(method.name));
        Set<String> statics = new HashSet<>();
        now.fields.forEach(field -> statics.add(field.name + field.desc));
        Set<String> again = new HashSet<>();
        FieldInitializers.findStaticSlices(now.name, now, statics).forEach((field, slice) -> {
            boolean changed = false;
            for (AbstractInsnNode insn : slice) {
                changed |= insn instanceof FieldInsnNode get && get.owner.equals(now.name)
                        && get.getOpcode() == Opcodes.GETSTATIC && again.contains(get.name + get.desc);
                if (insn instanceof InvokeDynamicInsnNode lambda) {
                    for (Object argument : lambda.bsmArgs) {
                        changed |= argument instanceof Handle handle && handle.getOwner().equals(now.name)
                                && !hooks.getOrDefault(handle.getName() + handle.getDesc(), Set.of())
                                        .equals(had.getOrDefault(handle.getName() + handle.getDesc(), Set.of()));
                    }
                }
            }
            if (changed && slice.getLast() instanceof FieldInsnNode put && !made.contains(PREFIX + put.name)) {
                again.add(field);
                addMaking(now, put, slice);
                recomputed.put(put.name, put.desc);
            }
        });
    }

    private static Map<String, InsnList> findSlices(ClassNode node, Set<String> statics) {
        Map<String, InsnList> slices = FieldInitializers.findStaticSlices(node.name, node, statics);
        Set<String> unread = Set.of();
        if (!slices.keySet().containsAll(statics)) {
            unread = new TreeSet<>(statics);
            unread.removeAll(slices.keySet());
            unread.retainAll(StaticRecomputation.findStored(node));
        }
        if (!unread.isEmpty()) {
            LOGGER.info("[Hotwire] {} keeps {} as they are: how its setup makes them could not be read", node.name,
                    unread);
        }
        return slices;
    }

    private static Map<String, Set<String>> findHooks(ClassNode node) {
        Map<String, Set<String>> hooks = new HashMap<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)
                        && HandlerGuards.findModInHandlerName(call.name) != null) {
                    hooks.computeIfAbsent(method.name + method.desc, key -> new HashSet<>())
                            .add(makeKey(call.name) + call.desc);
                }
            }
        }
        return hooks;
    }

    private static void addMaking(ClassNode now, FieldInsnNode put, InsnList slice) {
        slice.set(slice.getLast(), new InsnNode(Type.getType(put.desc).getOpcode(Opcodes.IRETURN)));
        MethodNode method = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                PREFIX + put.name, "()" + put.desc, null, null);
        method.instructions.add(slice);
        now.methods.add(method);
    }

    private static Map<String, String> addAfterMembersOnlyIn(ClassNode has, ClassNode lacks, ClassNode now,
            boolean dropped, Set<String> again) {
        Set<String> standing = new HashSet<>();
        for (MethodNode method : lacks.methods) {
            standing.add(makeKey(method.name) + method.desc);
        }
        Set<String> only = new HashSet<>();
        for (MethodNode method : has.methods) {
            String key = makeKey(method.name) + method.desc;
            if (!key.equals(method.name + method.desc) && !standing.contains(key)) {
                only.add(method.name + method.desc);
            }
        }
        Set<String> made = new HashSet<>();
        for (MethodNode method : now.methods) {
            made.add(method.name);
        }
        Set<String> stored = new HashSet<>();

        Set<String> written = new HashSet<>();
        Map<String, @Nullable InsnList> last = new LinkedHashMap<>();
        for (MethodNode method : has.methods) {
            if (!method.name.equals("<clinit>") || only.isEmpty()) {
                continue;
            }
            boolean after = false;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(has.name)
                        && only.contains(call.name + call.desc)) {
                    if (dropped) {
                        addWrites(has, call, written);
                    } else if (!again.contains(makeKey(call.name) + call.desc)) {
                        addWrittenBy(has, call, made, last);
                    }
                    after = true;
                } else if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                        && put.owner.equals(has.name)) {
                    last.remove(put.name + put.desc);
                    if (after && !made.contains(PREFIX + put.name)) {
                        stored.add(put.name + put.desc);
                    }
                    after = false;
                }
            }
        }
        written.removeIf(key -> made.contains(PREFIX + key.substring(0, key.indexOf(':'))));
        Map<String, String> recomputed = new LinkedHashMap<>();
        if (stored.isEmpty() && written.isEmpty() && last.isEmpty()) {
            return recomputed;
        }

        Map<String, InsnList> slicesOfHas = findSlices(has, stored);
        stored.removeIf(key -> {
            InsnList slice = slicesOfHas.get(key);
            if (slice == null) {
                return true;
            }
            for (AbstractInsnNode insn : slice) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(has.name)
                        && only.contains(call.name + call.desc)) {
                    return false;
                }
            }
            return true;
        });
        written.forEach(key -> stored.add(key.replace(":", "")));
        Map<String, InsnList> slices = findSlices(now, stored);

        slices.keySet().removeAll(last.keySet());
        last.forEach((field, slice) -> {
            if (slice != null) {
                slices.put(field, slice);
            }
        });
        slices.forEach((field, slice) -> {
            AbstractInsnNode store = slice.getLast();
            if (!(store instanceof FieldInsnNode put) || put.getOpcode() != Opcodes.PUTSTATIC) {
                return;
            }
            SLICES.put(now.name + "." + put.name, describeSlice(dropped ? "off" : "on", now, dropped ? has : lacks,
                    slice));
            addInner(now, put, slice);
            addMaking(now, put, slice);
            recomputed.put(put.name, put.desc);
        });
        return recomputed;
    }

    static boolean hasAddedObjectStatics(byte[] mixed, byte[] first, byte[] running) {
        Set<String> added = readObjectStatics(mixed);
        added.removeAll(readObjectStatics(first));
        added.retainAll(readObjectStatics(running));
        return !added.isEmpty();
    }

    private static Set<String> readObjectStatics(byte[] bytes) {
        Set<String> found = new HashSet<>();
        for (ClassHeader.Member field : ClassHeader.of(bytes).fields()) {
            if (field.isStatic() && (field.desc().startsWith("L") || field.desc().startsWith("["))) {
                found.add(field.name() + field.desc());
            }
        }
        return found;
    }

    static Map<String, String> addMadeFresh(ClassNode now, ClassNode first, ClassNode running) {
        Set<String> had = new HashSet<>();
        for (FieldNode field : first.fields) {
            had.add(field.name + field.desc);
        }
        Set<String> runs = new HashSet<>();
        for (FieldNode field : running.fields) {
            runs.add(field.name + field.desc);
        }
        Set<String> made = new HashSet<>();
        for (MethodNode method : now.methods) {
            made.add(method.name);
        }
        Set<String> fresh = new LinkedHashSet<>();
        for (FieldNode field : now.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0 && (field.desc.startsWith("L") || field.desc.startsWith("["))
                    && !had.contains(field.name + field.desc) && runs.contains(field.name + field.desc)
                    && !made.contains(PREFIX + field.name)
                    && !made.contains(FRESH_PREFIX + field.name)) {
                fresh.add(field.name + field.desc);
            }
        }
        Map<String, String> recomputed = new LinkedHashMap<>();
        if (fresh.isEmpty()) {
            return recomputed;
        }
        findSlices(now, fresh).forEach((field, slice) -> {
            AbstractInsnNode store = slice.getLast();
            if (!(store instanceof FieldInsnNode put) || put.getOpcode() != Opcodes.PUTSTATIC) {
                return;
            }
            slice.set(store, new InsnNode(Opcodes.ARETURN));
            MethodNode method = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                    FRESH_PREFIX + put.name, "()" + put.desc, null, null);
            method.instructions.add(slice);
            now.methods.add(method);
            recomputed.put(put.name, put.desc);
        });
        return recomputed;
    }

    private static void addEmptied(ClassNode now, Map<String, String> recomputed) {
        Set<String> made = new HashSet<>();
        for (MethodNode method : now.methods) {
            made.add(method.name);
        }
        Set<String> own = new HashSet<>();
        for (FieldNode field : now.fields) {
            int privateStatic = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE;
            if ((field.access & privateStatic) == privateStatic && field.desc.startsWith("Ljava/util/")) {
                own.add(field.name + field.desc);
            }
        }
        List<MethodNode> added = new ArrayList<>();
        for (MethodNode method : now.methods) {
            if (!method.name.equals("<clinit>")) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (!(insn instanceof FieldInsnNode put) || put.getOpcode() != Opcodes.PUTSTATIC
                        || !put.owner.equals(now.name) || !own.contains(put.name + put.desc)
                        || recomputed.containsKey(put.name) || made.contains(PREFIX + put.name)) {
                    continue;
                }
                AbstractInsnNode init = findReal(put.getPrevious());
                AbstractInsnNode dup = init == null ? null : findReal(init.getPrevious());
                AbstractInsnNode create = dup == null ? null : findReal(dup.getPrevious());
                if (init instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESPECIAL
                        && call.name.equals("<init>") && call.desc.equals("()V") && dup != null
                        && dup.getOpcode() == Opcodes.DUP && create instanceof TypeInsnNode type
                        && type.getOpcode() == Opcodes.NEW && type.desc.equals(call.owner)) {
                    MethodNode making = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC
                            | Opcodes.ACC_SYNTHETIC, PREFIX + put.name, "()" + put.desc, null, null);
                    making.instructions.add(new TypeInsnNode(Opcodes.NEW, type.desc));
                    making.instructions.add(new InsnNode(Opcodes.DUP));
                    making.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, type.desc, "<init>", "()V",
                            false));
                    making.instructions.add(new InsnNode(Opcodes.ARETURN));
                    added.add(making);
                    recomputed.put(put.name, put.desc);
                }
            }
        }
        now.methods.addAll(added);
    }

    private static @Nullable AbstractInsnNode findReal(@Nullable AbstractInsnNode insn) {
        AbstractInsnNode at = insn;
        while (at != null && at.getOpcode() < 0) {
            at = at.getPrevious();
        }
        return at;
    }

    private static void addWrites(ClassNode has, MethodInsnNode call, Set<String> into) {
        for (MethodNode handler : has.methods) {
            if (handler.name.equals(call.name) && handler.desc.equals(call.desc)) {
                for (AbstractInsnNode insn : handler.instructions) {
                    if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                            && put.owner.equals(has.name)) {
                        into.add(put.name + ":" + put.desc);
                    }
                }
            }
        }
    }

    private static void addWrittenBy(ClassNode has, MethodInsnNode call, Set<String> made,
            Map<String, @Nullable InsnList> into) {
        Set<String> written = new HashSet<>();
        addWrites(has, call, written);
        written.removeIf(key -> made.contains(PREFIX + key.substring(0, key.indexOf(':'))));
        MethodNode handler = written.isEmpty() ? null : ArgumentInitializers.findMethod(has, call.name, call.desc);
        if (handler == null) {
            return;
        }
        Set<String> fields = new HashSet<>();
        written.forEach(key -> fields.add(key.replace(":", "")));
        boolean branches = false;
        for (AbstractInsnNode insn : handler.instructions) {
            branches |= insn instanceof JumpInsnNode || insn instanceof TableSwitchInsnNode
                    || insn instanceof LookupSwitchInsnNode;
        }
        Map<String, InsnList> slices = Map.of();
        if (!branches) {
            ClassNode alone = new ClassNode();
            alone.name = has.name;
            MethodNode setup = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            setup.instructions = handler.instructions;
            alone.methods.add(setup);
            slices = FieldInitializers.findStaticSlices(has.name, alone, fields);
        }
        for (String field : fields) {
            into.put(field, slices.get(field));
        }
    }

    static Set<String> findSetupHandlerMods(byte[] bytes) {
        return findSetupHandlerMods(ClassNodes.read(bytes, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES));
    }

    private static Set<String> findSetupHandlerMods(ClassNode node) {
        Set<String> mods = new HashSet<>();
        for (MethodNode method : node.methods) {
            if (method.name.equals("<clinit>")) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                        String mod = HandlerGuards.findModInHandlerName(call.name);
                        if (mod != null) {
                            mods.add(mod);
                        }
                    }
                }
            }
        }
        return mods;
    }

    private static boolean callsAny(InsnList slice, String owner, Set<String> fresh) {
        for (AbstractInsnNode insn : slice) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(owner)
                    && fresh.contains(makeKey(call.name) + call.desc)) {
                return true;
            }
        }
        return false;
    }

    static int run(Class<?> type, Map<String, String> statics, InitHookReplay.StaticWriter writer) {
        if (statics.isEmpty()) {
            return 0;
        }
        MethodHandles.Lookup side = Linker.findCurrentLookup(type);
        if (side == null) {
            LOGGER.error("[Hotwire] {} has no sidecar to make {} again", type.getName(), statics.keySet());
            return statics.size();
        }
        int failed = 0;
        IdentityHashMap<Object, Object> replaced = new IdentityHashMap<>();
        for (Map.Entry<String, String> entry : statics.entrySet()) {
            try {
                Field field = findField(type, entry.getKey());
                if (field == null) {
                    LOGGER.debug("[Hotwire] {}.{} is held nowhere now; no static to make again", type.getName(),
                            entry.getKey());
                    continue;
                }

                if (!Modifier.isStatic(field.getModifiers())) {
                    LOGGER.debug("[Hotwire] {}.{} is an instance field; no static to make again", type.getName(),
                            entry.getKey());
                    continue;
                }
                field.setAccessible(true);
                Object old = field.get(null);

                if (old != null && ReplacedStatics.isGoingBack(field, old)) {
                    continue;
                }
                boolean changed = hasMethodOf(side, PREFIX + entry.getKey(), field.getType());
                if (changed && old != null && takeInner(side, field, old, replaced)) {
                    LOGGER.info("[Hotwire] {}.{} keeps its object; what it holds took what the setup the mods give"
                            + " it now made", type.getName(), entry.getKey());
                    continue;
                }

                if (!changed && old != null) {
                    continue;
                }

                if (!InitHookReplay.isGameClass(Type.getInternalName(type)) && old != null
                        && Objects.equals(Tripwire.findOwner(old.getClass()), Tripwire.findOwner(type))) {
                    continue;
                }
                MethodHandle making = side.findStatic(side.lookupClass(), (changed ? PREFIX : FRESH_PREFIX)
                        + entry.getKey(), MethodType.methodType(field.getType()));
                Object made = MethodHandleProxies.asInterfaceInstance(Supplier.class, making).get();

                if (isEmptySameKind(old, made)) {
                    continue;
                }
                copyElements(old, made);
                if (takeStateOf(field, old, made, replaced)) {
                    LOGGER.info("[Hotwire] {}.{} ({}) took in place what the setup the mods give it now made, so what"
                            + " holds it sees it too", type.getName(), entry.getKey(), old.getClass().getName());
                    continue;
                }
                if (old != null && !old.equals(made) && isWireCodec(field.getType().getName())
                        && InitHookRuns.isBringingIn()) {
                    throw new IllegalStateException("the game's packet types keep the old codec, a "
                            + old.getClass().getName() + " that cannot take the state of a "
                            + (made == null ? null : made.getClass().getName()));
                }
                writer.write(field, made);
                if (old != null) {
                    ReplacedStatics.noteWritten(field, old, made, writer);
                }
                if (old != null && made != null) {
                    replaced.put(old, made);
                }
                LOGGER.info("[Hotwire] {}.{} was made again by the setup the mods give it now{}", type.getName(),
                        entry.getKey(), Modifier.isFinal(field.getModifiers()) ? " (a final)" : "");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                failed++;

                LOGGER.info("[Hotwire] {}.{} was sliced as (made at, MixinExtras bridges in the mix and as it ran, then"
                        + " each instruction's opcode, a local's number or a call's argument count after a dot, a"
                        + " call's name or mod): {}", type.getName(), entry.getKey(),
                        SLICES.get(Type.getInternalName(type) + "." + entry.getKey()));
                LOGGER.error("[Hotwire] {}.{} could not be made again by its new setup", type.getName(),
                        entry.getKey(), e);
            }
        }
        ReplacedStatics.swap(replaced);
        return failed;
    }

    private static String describeSlice(String at, ClassNode now, @Nullable ClassNode ran, InsnList slice) {
        StringBuilder out = new StringBuilder();
        for (AbstractInsnNode insn : slice) {
            int opcode = insn.getOpcode();
            if (insn instanceof VarInsnNode local) {
                out.append(' ').append(opcode).append('.').append(local.var);
            } else if (insn instanceof MethodInsnNode call) {
                String mod = HandlerGuards.findModInHandlerName(call.name);
                out.append(' ').append(opcode).append('.').append(Type.getArgumentTypes(call.desc).length).append(' ')
                        .append(mod != null ? mod : call.name);
            } else if (opcode >= 0) {
                out.append(' ').append(opcode);
            }
        }
        String ops = out.length() <= SLICE_SAID ? out.toString() : " …" + out.substring(out.length() - SLICE_SAID);
        return at + ' ' + countBridges(now) + ' ' + (ran == null ? -1 : countBridges(ran)) + ops;
    }

    private static long countBridges(ClassNode node) {
        return node.methods.stream().filter(method -> method.name.startsWith("mixinextras$bridge$")).count();
    }

    static @Nullable Field findField(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException notOwn) {
            Class<?> holder = FieldHolders.findHolderClassOf(type);
            if (holder == null) {
                return null;
            }
            try {
                Field held = holder.getDeclaredField(name);
                FieldHolders.startStatics(type);
                return held;
            } catch (NoSuchFieldException notHeld) {
                return null;
            }
        }
    }

    private static void addInner(ClassNode now, FieldInsnNode put, InsnList slice) {
        AbstractInsnNode last = put.getPrevious();
        while (last != null && last.getOpcode() < 0) {
            last = last.getPrevious();
        }
        if (!(last instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC) {
            return;
        }
        Type[] args = Type.getArgumentTypes(call.desc);
        if (args.length != 2 || args[0].getSize() != 1 || args[1].getSort() != Type.OBJECT) {
            return;
        }
        Map<LabelNode, LabelNode> labels = new HashMap<>();
        for (AbstractInsnNode insn : slice) {
            if (insn instanceof LabelNode label) {
                labels.put(label, new LabelNode());
            }
        }
        InsnList copy = new InsnList();
        int end = slice.indexOf(call);
        for (int at = 0; at < end; at++) {
            copy.add(slice.get(at).clone(labels));
        }
        copy.add(new InsnNode(Opcodes.SWAP));
        copy.add(new InsnNode(Opcodes.POP));
        copy.add(new InsnNode(Opcodes.ARETURN));
        MethodNode method = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                INNER_PREFIX + put.name, "()" + args[1].getDescriptor(), null, null);
        method.instructions.add(copy);
        now.methods.add(method);
    }

    private static boolean takeInner(MethodHandles.Lookup side, Field field, Object old,
            IdentityHashMap<Object, Object> replaced) throws ReflectiveOperationException {
        Method inner = null;
        for (Method method : side.lookupClass().getDeclaredMethods()) {
            if (method.getName().equals(INNER_PREFIX + field.getName()) && method.getParameterCount() == 0) {
                inner = method;
            }
        }
        if (inner == null) {
            return false;
        }
        MethodHandle making = side.findStatic(side.lookupClass(), inner.getName(),
                MethodType.methodType(inner.getReturnType()));
        Object made = MethodHandleProxies.asInterfaceInstance(Supplier.class, making).get();
        if (made == null) {
            return false;
        }
        for (Class<?> at = old.getClass(); at != Object.class; at = at.getSuperclass()) {
            for (Field part : at.getDeclaredFields()) {
                if (!Modifier.isStatic(part.getModifiers()) && !part.getType().isPrimitive()
                        && part.trySetAccessible()) {
                    Object inside = part.get(old);
                    if (inside != null && inside.getClass() == made.getClass()) {
                        return takeStateOf(field, inside, made, replaced);
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasMethodOf(MethodHandles.Lookup side, String name, Class<?> valueType) {
        for (Method method : side.lookupClass().getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getReturnType() == valueType
                    && method.getParameterCount() == 0) {
                return true;
            }
        }
        return false;
    }

    static boolean isWireCodec(String type) {
        return type.equals("net.minecraft.network.codec.StreamCodec") || type.equals("net.minecraft.class_9139");
    }

    @SuppressWarnings("ReferenceEquality")
    static boolean takeStateOf(Field holder, @Nullable Object old, @Nullable Object made,
            IdentityHashMap<Object, Object> replaced) throws IllegalAccessException {
        Map<Field, Object> before = giveState(old, made);
        if (old == null || before == null) {
            return false;
        }
        IdentityHashMap<Object, Object> parts = new IdentityHashMap<>();
        for (Map.Entry<Field, Object> entry : before.entrySet()) {
            Object was = entry.getValue();
            Object now = entry.getKey().get(old);

            if (was != null && now != null && was != now && Tripwire.isOfOffMod(was.getClass())) {
                replaced.put(was, now);
                parts.put(was, now);
            }
        }
        ReplacedStatics.noteInPlace(holder, old, before, parts);
        return true;
    }

    @SuppressWarnings("ReferenceEquality")
    static @Nullable Map<Field, Object> giveState(@Nullable Object old, @Nullable Object made)
            throws IllegalAccessException {
        if (old == null || made == null || old == made || old.getClass() != made.getClass()
                || old.getClass().isArray() || old.getClass().isHidden()) {
            return null;
        }
        List<Field> fields = new ArrayList<>();
        for (Class<?> at = old.getClass(); at != Object.class; at = at.getSuperclass()) {
            if (at.getName().startsWith("java.") || at.getName().startsWith("jdk.")) {
                return null;
            }
            for (Field field : at.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    if (!field.trySetAccessible()) {
                        return null;
                    }
                    fields.add(field);
                }
            }
        }
        Map<Field, Object> before = new LinkedHashMap<>();
        for (Field field : fields) {
            before.put(field, field.get(old));
        }
        for (Field field : fields) {
            FinalWrites.write(field, old, field.get(made));
        }
        return before;
    }

    @SuppressWarnings("ReferenceEquality")
    static boolean isEmptySameKind(@Nullable Object old, @Nullable Object made) {
        return old != null && made != null && old != made && old.getClass() == made.getClass()
                && ((made instanceof Collection<?> collection && !(made instanceof Queue<?>) && collection.isEmpty())
                || (made instanceof Map<?, ?> map && map.isEmpty()));
    }

    @SuppressWarnings({"unchecked", "checkstyle:IllegalCatch", "ReferenceEquality"})

    static void copyElements(@Nullable Object old, @Nullable Object made) {
        if (old == null || made == null || old == made) {
            return;
        }
        if (old.getClass().isArray() && old.getClass() == made.getClass()) {
            System.arraycopy(old, 0, made, 0, Math.min(Array.getLength(old), Array.getLength(made)));
            return;
        }
        try {
            if (old instanceof Map<?, ?> was && made instanceof Map<?, ?> now) {
                Map<Object, Object> into = (Map<Object, Object>) now;
                for (Map.Entry<?, ?> entry : List.copyOf(was.entrySet())) {
                    if (!isOfOff(entry.getKey()) && !isOfOff(entry.getValue())) {
                        into.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                }
            } else if (old instanceof Collection<?> was && made instanceof Collection<?> now
                    && !(old instanceof Queue<?>)) {
                Collection<Object> into = (Collection<Object>) now;
                for (Object element : List.copyOf(was)) {
                    if (!isOfOff(element) && !into.contains(element)) {
                        into.add(element);
                    }
                }
            }
        } catch (RuntimeException e) {
            LOGGER.debug("[Hotwire] what {} held could not be carried into the one made again: {}",
                    old.getClass().getName(), e.toString());
        }
    }

    private static boolean isOfOff(@Nullable Object value) {
        return value != null && Tripwire.isOfOffMod(value.getClass());
    }
}
