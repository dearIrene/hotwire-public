package dev.moon.hotwire.redefine;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SaveHooks {
    private static final Logger LOGGER = LoggerFactory.getLogger(SaveHooks.class);

    private static final Set<String> SAVE_METHODS = Set.of("saveWithoutId", "load", "addAdditionalSaveData",
            "readAdditionalSaveData", "save", "saveAsPassenger", "saveAdditional", "loadAdditional",
            "loadWithComponents", "loadCustomOnly", "saveWithFullMetadata", "saveWithoutMetadata", "saveCustomOnly",
            "saveWithId", "saveCustomAndMetadata", "saveMetadata",
            "method_5647", "method_5651", "method_5652", "method_5749", "method_5662", "method_5786",
            "method_11007", "method_11014", "method_58690", "method_58691", "method_38242", "method_71399",
            "method_38244", "method_71400", "method_58692", "method_71401", "method_38243", "method_59535",
            "method_10999", "method_14943",

            "write", "parse", "copyOf", "setTagData", "method_12410", "method_61793", "method_61794", "method_158",
            "method_7384", "method_7397",

            "read", "method_2992", "method_2993");

    private static final Set<String> SAVED_TYPES = Set.of("net/minecraft/nbt/CompoundTag",
            "net/minecraft/world/level/storage/ValueInput", "net/minecraft/world/level/storage/ValueOutput",
            "net/minecraft/class_2487", "net/minecraft/class_11368", "net/minecraft/class_11372",
            "net/minecraft/nbt/ListTag", "net/minecraft/class_2499",
            "net/minecraft/world/level/storage/ValueInput$TypedInputList", "net/minecraft/class_11368$class_11369",
            "net/minecraft/world/level/storage/ValueOutput$TypedOutputList", "net/minecraft/class_11372$class_11373",
            "net/minecraft/world/level/chunk/storage/SerializableChunkData", "net/minecraft/class_2852");

    private static final Map<String, String> COPY_POINTS = Map.of(
            "restoreFrom", "net/minecraft/server/level/ServerPlayer", "method_14203", "net/minecraft/class_3222",
            "convertTo", "net/minecraft/world/entity/Mob", "method_29243", "net/minecraft/class_1308",
            "method_63631", "net/minecraft/class_1308");
    private static final MethodHandle RUN;

    static {
        try {
            RUN = MethodHandles.lookup().findStatic(SaveHooks.class, "run", MethodType.methodType(Object.class,
                    MethodHandle.class, MethodHandle.class, String.class, AtomicBoolean.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private SaveHooks() {
    }

    public static boolean isSaveMethod(String name, String desc) {
        String own = InitHookReplay.findMoment(name);
        String copied = COPY_POINTS.get(own);
        if (copied != null) {
            return names(desc, Set.of(copied));
        }
        return SAVE_METHODS.contains(own) && names(desc, SAVED_TYPES);
    }

    static boolean mayHoldData(ClassNode node, String caller, MethodInsnNode call) {
        if (COPY_POINTS.containsKey(InitHookReplay.findMoment(caller))
                || Type.getReturnType(call.desc).getSort() != Type.VOID) {
            return true;
        }
        for (MethodNode hook : node.methods) {
            if (hook.name.equals(call.name) && hook.desc.equals(call.desc)) {
                return readsMoreThanItself(hook, node.name);
            }
        }
        return true;
    }

    private static boolean readsMoreThanItself(MethodNode hook, String owner) {
        Map<Integer, Boolean> objects = new HashMap<>();
        int slot = 0;
        if ((hook.access & Opcodes.ACC_STATIC) == 0) {
            objects.put(slot++, true);
        }
        for (Type argument : Type.getArgumentTypes(hook.desc)) {
            if (argument.getSort() >= Type.ARRAY) {
                objects.put(slot, argument.getInternalName().equals(owner));
            }
            slot += argument.getSize();
        }
        int read = -1;
        for (AbstractInsnNode insn : hook.instructions) {
            if (insn instanceof MethodInsnNode || insn instanceof InvokeDynamicInsnNode) {
                return true;
            }
            if (insn.getOpcode() == Opcodes.ALOAD && objects.containsKey(((VarInsnNode) insn).var)) {
                int one = ((VarInsnNode) insn).var;
                if (!objects.getOrDefault(one, false) || (read >= 0 && read != one)) {
                    return true;
                }
                read = one;
            }
        }
        return false;
    }

    private static boolean names(String desc, Set<String> types) {
        for (Type type : Type.getArgumentTypes(desc)) {
            if (type.getSort() == Type.OBJECT && types.contains(type.getInternalName())) {
                return true;
            }
        }
        Type returned = Type.getReturnType(desc);
        return returned.getSort() == Type.OBJECT && types.contains(returned.getInternalName());
    }

    static MethodHandle wrap(MethodHandle handler, MethodHandle standIn, String mixin) {
        MethodType type = handler.type();
        return MethodHandles.insertArguments(RUN, 0, handler, standIn, mixin, new AtomicBoolean())
                .asCollector(Object[].class, type.parameterCount()).asType(type);
    }

    @SuppressWarnings("UnusedMethod")
    private static @Nullable Object run(MethodHandle handler, MethodHandle standIn, String mixin, AtomicBoolean said,
            Object[] arguments) throws Throwable {
        boolean before = Tripwire.markHotwireWork(true);
        try {
            return handler.invokeWithArguments(arguments);
        } catch (RuntimeException | LinkageError e) {
            if (said.compareAndSet(false, true)) {
                LOGGER.info("[Hotwire] {}'s save hook threw while its mod is off, and is skipped: {}", mixin,
                        e.toString());
            }
        } finally {
            Tripwire.markHotwireWork(before);
        }
        return standIn.invokeWithArguments(arguments);
    }

    public static void noteRun(String internalName, String mixin) {
        ClassState.of(internalName).addSaveRun(mixin);
    }

    static final String ADDED = "a hook of a mod that was not on as the game started";

    public static boolean isOfAddedMod(String why) {
        return why.contains(ADDED);
    }

    static void noteLost(String internalName, String mixin, String why) {
        ClassState.of(internalName).addSaveLost(mixin, why);
    }

    public static Map<String, String> findStopped(Collection<String> mods) {
        Map<String, String> found = new TreeMap<>();
        if (mods.isEmpty()) {
            return found;
        }
        ClassState.visitAll((internalName, state) -> {
            if (LIST_ENTRIES.contains(internalName)) {
                return;
            }
            state.getSavesLost().forEach((mixin, why) -> addIfOf(mods, mixin, why + " in " + internalName, found));
            Map<String, String> whys = state.getUnflippableWhy();
            for (String mixin : state.getSavesRun()) {
                if (state.getUnflippable().contains(mixin) && !HandlerGuards.IN_CONSTRUCTOR.equals(whys.get(mixin))) {
                    addIfOf(mods, mixin, internalName + " is rebuilt without it", found);
                }
            }
        });
        return found;
    }

    public static boolean isRunWhileOff(String internalName, String mixin) {
        ClassState state = ClassState.find(internalName);
        return state != null && state.getSavesRun().contains(mixin) && !LIST_ENTRIES.contains(internalName);
    }

    public static List<String> findMisnamed(Collection<String> real) {
        Set<String> written = new HashSet<>(SAVED_TYPES);
        written.addAll(COPY_POINTS.values());
        written.addAll(LIST_ENTRIES);
        return real.stream().filter(name -> !written.contains(name)).map(name -> name + " is not among the save hooks' names").toList();
    }

    private static final Set<String> LIST_ENTRIES = Set.of("net/minecraft/client/multiplayer/ServerData",
            "net/minecraft/class_642");

    private static void addIfOf(Collection<String> mods, String mixin, String why, Map<String, String> found) {
        String mod = Linker.findMixinOwner(mixin.replace('.', '/'));
        if (mod != null && mods.contains(mod)) {
            found.putIfAbsent(mod, mixin + " (" + why + ")");
        }
    }
}
