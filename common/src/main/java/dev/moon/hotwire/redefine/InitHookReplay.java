package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.classfile.GameNames;
import dev.moon.hotwire.seam.Games;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicVerifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class InitHookReplay {
    private static final Logger LOGGER = LoggerFactory.getLogger(InitHookReplay.class);

    private static final String OWN = "hotwire$";
    static final String ON_OBJECTS = "hotwire$passedHooks";
    private static final String START_ARGUMENTS = Type.getInternalName(StartArguments.class);
    static final String ON_CLASS = "hotwire$passedStaticHooks";

    static final String LATE_ON_OBJECTS = "hotwire$passedLoadHooks";

    static final String EARLY_ON_OBJECTS = "hotwire$passedHooksBeforeStart";
    static final String LATE_ON_CLASS = "hotwire$passedStaticLoadHooks";
    static final String EARLY_ON_CLASS = "hotwire$passedStaticHooksFirst";
    private static final String CALLBACK = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";

    static final Set<String> RUN = ConcurrentHashMap.newKeySet();

    static final Set<String> JOINS = ConcurrentHashMap.newKeySet();
    private static volatile Function<String, Set<String>> succeeded = key -> Set.of();
    private static volatile StaticWriter statics = (field, value) -> {
        throw new IllegalAccessException("no writer of statics is set");
    };

    public record Due(Set<String> onObjects, Set<String> onClass, Map<String, String> statics, List<String> missed,
            Set<String> unset, Set<String> caughtUp, Set<String> lateOnObjects, Set<String> lateOnClass,
            Set<String> succeeding, Set<String> earlyOnObjects, Set<String> builtWith, Set<String> earlyOnClass) {
        public Due {
            earlyOnClass = Set.copyOf(earlyOnClass);
            builtWith = Set.copyOf(builtWith);
            earlyOnObjects = Set.copyOf(earlyOnObjects);
            succeeding = Set.copyOf(succeeding);
            onObjects = Set.copyOf(onObjects);
            onClass = Set.copyOf(onClass);

            statics = Collections.unmodifiableMap(new LinkedHashMap<>(statics));
            missed = List.copyOf(missed);
            unset = Set.copyOf(unset);
            caughtUp = Set.copyOf(caughtUp);
            lateOnObjects = Set.copyOf(lateOnObjects);
            lateOnClass = Set.copyOf(lateOnClass);
        }

        public Due(Set<String> onObjects, Set<String> onClass, Map<String, String> statics, List<String> missed,
                Set<String> unset, Set<String> caughtUp) {
            this(onObjects, onClass, statics, missed, unset, caughtUp, Set.of(), Set.of(), Set.of(), Set.of(),
                    Set.of(), Set.of());
        }
    }

    public interface StaticWriter {
        void write(Field field, Object value) throws IllegalAccessException;
    }

    static final class Addition {
        private final byte[] bytes;
        private final @Nullable Due due;

        Addition(byte[] bytes, @Nullable Due due) {
            this.bytes = bytes;
            this.due = due;
        }

        byte[] getBytes() {
            return this.bytes;
        }

        @Nullable Due findDue() {
            return this.due;
        }
    }

    private record Site(String moment, MethodInsnNode call) {
    }

    private InitHookReplay() {
    }

    static List<Object> getLongLived() {
        return Games.getNow().findLongLived();
    }

    static StaticWriter getStatics() {
        return statics;
    }

    public static void writeStaticsWith(StaticWriter writer) {
        statics = writer;
    }

    public static List<String> findGainedAtStart(Map<String, Due> hooked, Set<String> updating) {
        List<String> gained = new ArrayList<>();
        if (updating.isEmpty()) {
            return gained;
        }
        hooked.forEach((name, due) -> {
            for (Set<String> keys : List.of(due.earlyOnClass(), due.onClass(), due.lateOnClass())) {
                for (String key : keys) {
                    int at = key.indexOf('$');
                    if (at > 0 && updating.contains(key.substring(0, at))) {
                        gained.add(name + " " + key);
                    }
                }
            }
        });
        gained.sort(null);
        return gained;
    }

    public static void nameSucceededWith(Function<String, Set<String>> names) {
        succeeded = names;
    }

    static Addition add(String name, byte[] mixed, byte[] running, byte @Nullable [] first) {
        return add(name, mixed, running, first, null, null);
    }

    static Addition add(String name, byte[] mixed, byte[] running, byte @Nullable [] first,
            byte @Nullable [] previous, byte @Nullable [] original) {
        Set<String> once = new HashSet<>(Games.getNow().getStartupMethods(name));
        Set<String> setup = new HashSet<>();
        once.addAll(findMadeOnly(mixed, name, setup));
        Set<String> joins = Games.getNow().getJoinMethods(name);
        Set<String> fresh = findKeys(mixed, name, once);
        Set<String> elsewhere = original == null ? Set.of() : findStaticsElsewhere(mixed, original, running, previous);
        Set<String> atSetup = setup.isEmpty() ? new HashSet<>() : findKeysIn(mixed, name, setup);
        if (!atSetup.isEmpty()) {
            for (byte[] had : new byte[][] {running, first, previous}) {
                atSetup.removeAll(had == null ? Set.of() : findKeys(had, name, method -> true));
            }
        }
        atSetup.removeIf(key -> RUN.contains(name + " " + key));
        if (fresh.isEmpty() && joins.isEmpty() && elsewhere.isEmpty() && atSetup.isEmpty()) {
            return addStaticsOnly(mixed, original, running, previous);
        }
        fresh.removeAll(findKeys(running, name, once));
        if (!fresh.isEmpty()) {
            fresh.removeAll(findKeys(running, name, method -> true));
        }
        if (first != null && !fresh.isEmpty()) {
            fresh.removeAll(findKeys(first, name, method -> true));
        }
        if (previous != null && !fresh.isEmpty()) {
            fresh.removeAll(findKeys(previous, name, method -> true));
        }
        fresh.removeIf(key -> RUN.contains(name + " " + key));

        if (!joins.isEmpty()) {
            Set<String> again = findKeysIn(mixed, name, joins);
            Set<String> had = findKeysIn(running, name, joins);
            if (previous != null) {
                had.addAll(findKeysIn(previous, name, joins));
            }
            had.removeAll(MissedJoins.find(name, mixed).keySet());
            again.removeAll(had);
            again.forEach(key -> JOINS.add(name + " " + key));
            fresh.addAll(again);
        }
        if (fresh.isEmpty() && elsewhere.isEmpty() && atSetup.isEmpty()) {
            return addStaticsOnly(mixed, original, running, previous);
        }
        if (!fresh.isEmpty()) {
            LOGGER.info("[Hotwire] {} hooks of {} count as missed; of its hooks at those moments the mix has {}, the"
                    + " running class {} ({} anywhere), the first {}, the last mix {}", fresh.size(), name,
                    findKeys(mixed, name, once).size(), findKeys(running, name, once).size(),
                    findKeys(running, name, method -> true).size(),
                    first == null ? -1 : findKeys(first, name, once).size(),
                    previous == null ? -1 : findKeys(previous, name, once).size());
        }

        Set<String> succeeding = new TreeSet<>();
        for (String key : fresh) {
            for (String old : succeeded.apply(key)) {
                if (RUN.contains(name + " " + old) || findKeys(running, name, once).contains(old)
                        || (first != null && findKeys(first, name, once).contains(old))
                        || (previous != null && findKeys(previous, name, once).contains(old))) {
                    succeeding.add(key);
                }
            }
        }
        ClassNode now = ClassNodes.read(mixed, 0);

        Set<String> finals = StoredArguments.findFinals(running);
        InsnList onObjects = new InsnList();
        InsnList onClass = new InsnList();
        InsnList lateOnObjects = new InsnList();
        InsnList lateOnClass = new InsnList();
        Set<String> objectKeys = new LinkedHashSet<>();
        Set<String> classKeys = new LinkedHashSet<>();
        Set<String> lateObjectKeys = new LinkedHashSet<>();
        Set<String> lateClassKeys = new LinkedHashSet<>();

        InsnList earlyOnObjects = new InsnList();
        Set<String> earlyObjectKeys = new LinkedHashSet<>();

        InsnList earlyOnClass = new InsnList();
        Set<String> earlyClassKeys = new LinkedHashSet<>();
        for (String owner : elsewhere) {
            FieldInitializers.findStaticSlices(owner, now, findStaticStores(mixed, owner)).forEach((field, slice) -> {
                if (isWhole(now, slice)) {
                    onClass.add(slice);
                    classKeys.add("<clinit> " + owner + "." + field);
                }
            });
        }

        Set<String> late = new HashSet<>(joins);
        late.removeAll(Games.getNow().getStartupMethods(name));
        late.addAll(Games.getNow().getLoadFinishedMethods(name));
        List<String> missed = new ArrayList<>();
        Set<String> unset = new TreeSet<>();
        Set<String> caughtUp = new TreeSet<>();
        Set<String> read = new LinkedHashSet<>(once);
        read.addAll(joins);
        Map<String, Site> calls = findCalls(now, read);

        Set<String> valueKeys = new HashSet<>();
        for (String key : fresh) {
            Site site = isHandler(key) ? null : findCallOutsideStatics(now, key, read);
            if (site != null && site.moment().equals("<init>") && calls.putIfAbsent(key, site) == null) {
                valueKeys.add(key);
            }
        }
        Set<String> replayed = new HashSet<>();

        Set<String> ownFields = new HashSet<>();
        if (original != null) {
            ClassNodes.read(original, ClassReader.SKIP_CODE).fields.forEach(field -> ownFields.add(field.name));
        }

        Set<String> ran = new HashSet<>();
        visitInOrder(calls, now, (key, site) -> {
            MethodNode handler = ArgumentInitializers.findMethod(now, site.call().name, site.call().desc);
            if (!fresh.contains(key) || handler == null || (joins.contains(site.moment()) && isPastLoop(now, site))) {
                return;
            }
            if (valueKeys.contains(key)) {
                MethodNode moment = findMethodOf(now, site.call());
                InsnList replay = moment == null ? null : ValueHooks.buildReplay(now, moment, site.call(), handler,
                        finals);
                if (replay != null && isWhole(now, replay)) {
                    onObjects.add(replay);
                    objectKeys.add(key);
                    replayed.add(key);
                }
                return;
            }

            boolean onObject = site.call().getOpcode() != Opcodes.INVOKESTATIC || site.moment().equals("<init>");
            StringBuilder why = new StringBuilder();
            String unsetRead = original == null ? null : findUnsetRead(now, handler, ownFields, ran);
            if (unsetRead != null) {
                missed.add(name + "." + site.moment() + " ran before " + key + " was there, which reads " + unsetRead
                        + ", set by a hook of a moment that is not run again");
                if (onObject) {
                    unset.addAll(ConstructedFields.findReliedSetBy(mixed, site.call().name, site.call().desc));
                }
                unset.addAll(findStaticWrites(handler));
                return;
            }
            InsnList invocation = buildInvocation(now, site, handler, finals, why);
            if (invocation != null && !isWhole(now, invocation)) {
                why.append("what they were made from is no code that stands alone");
                invocation = null;
            }
            if (invocation != null) {
                ran.add(handler.name);
            }
            if (invocation == null) {
                missed.add(name + "." + site.moment() + " ran before " + key + " was there, which reads that"
                        + " moment's arguments: " + why);
                if (onObject) {
                    unset.addAll(ConstructedFields.findReliedSetBy(mixed, site.call().name, site.call().desc));
                }
                unset.addAll(findStaticWrites(handler));
            } else if (late.contains(site.moment())) {
                (onObject ? lateOnObjects : lateOnClass).add(invocation);
                (onObject ? lateObjectKeys : lateClassKeys).add(key);
            } else if (onObject && isBeforeStart(now, site)) {
                earlyOnObjects.add(invocation);
                earlyObjectKeys.add(key);
                caughtUp.addAll(ConstructedFields.findReliedSetBy(mixed, site.call().name, site.call().desc));
            } else if (!onObject && isBeforeOwnStatics(now, site)) {
                earlyOnClass.add(invocation);
                earlyClassKeys.add(key);
            } else {
                (onObject ? onObjects : onClass).add(invocation);
                (onObject ? objectKeys : classKeys).add(key);
                if (onObject) {
                    caughtUp.addAll(ConstructedFields.findReliedSetBy(mixed, site.call().name, site.call().desc));
                }
            }
        });

        Set<String> builtWith = new TreeSet<>();
        Set<String> values = new LinkedHashSet<>(fresh);
        values.removeIf(InitHookReplay::isHandler);

        values.removeIf(key -> {
            Site site = findCallOutsideStatics(now, key, read);
            if (site == null) {
                return false;
            }
            if (replayed.contains(key)) {
                return true;
            }
            MethodNode handler = ArgumentInitializers.findMethod(now, site.call().name, site.call().desc);
            Set<String> statics = handler == null ? Set.of() : findStaticWrites(handler);
            if (handler != null && site.moment().equals("<init>")
                    && Type.getReturnType(handler.desc).getSort() != Type.VOID
                    && !Type.getReturnType(handler.desc).getClassName().startsWith("java.time.")
                    && !ClassNodes.returnsArgument(handler)) {
                builtWith.add(key);
            }
            missed.add(name + "." + site.moment() + " ran before " + key + " was there, a wrapping hook that is not"
                    + " run again" + (statics.isEmpty() ? "" : ", which keeps " + statics));
            unset.addAll(statics);
            return true;
        });
        Map<String, String> recomputed = new LinkedHashMap<>(values.isEmpty() ? Map.of()
                : ChangedStatics.add(now, values));
        ClassNode runs = RetainedInitializers.read(running);
        Set<String> runningNow = new HashSet<>(classKeys);
        runningNow.addAll(earlyClassKeys);
        runningNow.addAll(lateClassKeys);
        recomputed.putAll(ChangedStatics.addSwitched(now, findLastMix(previous, runs), runningNow));
        if (original != null) {
            recomputed.putAll(ChangedStatics.addMadeFresh(now, RetainedInitializers.read(original), runs));
        }
        findBuiltFrom(now, recomputed).forEach(field -> {
            unset.add(field);
            missed.add(name + "'s constructors built them from the old " + field);
        });

        SetupCalls.find(now, setup, atSetup).forEach((key, again) -> {
            if (isWhole(now, again)) {
                earlyOnClass.add(again);
                earlyClassKeys.add(key);
            }
        });
        if (objectKeys.isEmpty() && classKeys.isEmpty() && lateObjectKeys.isEmpty() && lateClassKeys.isEmpty()
                && earlyObjectKeys.isEmpty() && earlyClassKeys.isEmpty() && recomputed.isEmpty()
                && missed.isEmpty()) {
            return new Addition(mixed, null);
        }
        classKeys.addAll(recomputed.isEmpty() ? Set.of() : values);
        if (!objectKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, ON_OBJECTS, onObjects));
        }
        if (!classKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, ON_CLASS,
                    onClass));
        }
        if (!lateObjectKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, LATE_ON_OBJECTS, lateOnObjects));
        }
        if (!earlyObjectKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, EARLY_ON_OBJECTS,
                    earlyOnObjects));
        }
        if (!lateClassKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, LATE_ON_CLASS,
                    lateOnClass));
        }
        if (!earlyClassKeys.isEmpty()) {
            now.methods.add(makeMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                    EARLY_ON_CLASS, earlyOnClass));
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        now.accept(writer);
        return new Addition(writer.toByteArray(), new Due(objectKeys, classKeys, recomputed, missed, unset, caughtUp,
                lateObjectKeys, lateClassKeys, succeeding, earlyObjectKeys, builtWith, earlyClassKeys));
    }

    static boolean isGameClass(String name) {
        return GameNames.isGameInternal(name);
    }

    private static ClassNode findLastMix(byte @Nullable [] previous, ClassNode runs) {
        return previous == null ? runs : RetainedInitializers.read(previous);
    }

    private static Addition addStaticsOnly(byte[] mixed, byte @Nullable [] original, byte[] running,
            byte @Nullable [] previous) {
        ClassNode now = ClassNodes.read(mixed, 0);
        ClassNode runs = RetainedInitializers.read(running);
        Map<String, String> recomputed = new LinkedHashMap<>(ChangedStatics.addSwitched(now,
                findLastMix(previous, runs), Set.of()));
        if (original != null && ChangedStatics.hasAddedObjectStatics(mixed, original, running)) {
            recomputed.putAll(ChangedStatics.addMadeFresh(now, RetainedInitializers.read(original), runs));
        }
        if (recomputed.isEmpty()) {
            return new Addition(mixed, null);
        }
        Set<String> built = findBuiltFrom(now, recomputed);
        List<String> missed = new ArrayList<>();
        for (String field : built) {
            missed.add(now.name + "'s constructors built them from the old " + field);
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        now.accept(writer);
        return new Addition(writer.toByteArray(), new Due(Set.of(), Set.of(), recomputed, missed, built, Set.of()));
    }

    private static Set<String> findBuiltFrom(ClassNode now, Map<String, String> recomputed) {
        Set<String> read = new TreeSet<>();
        for (MethodNode method : now.methods) {
            if (!method.name.equals("<init>")) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode get && get.getOpcode() == Opcodes.GETSTATIC
                        && get.owner.equals(now.name) && get.desc.length() == 1
                        && get.desc.equals(recomputed.get(get.name))) {
                    read.add(get.name);
                }
            }
        }
        return read;
    }

    static String findMoment(String method) {
        int wrapped = method.indexOf("$mixinextras$wrapped$");
        return wrapped < 0 ? method : method.substring(0, wrapped);
    }

    private static Set<String> findKeys(byte[] bytes, String owner, Set<String> once) {
        return findKeys(bytes, owner, method -> method.equals("<init>") || method.equals("<clinit>")
                || once.contains(method));
    }

    static Set<String> findMadeOnly(byte[] bytes, String owner, Set<String> setup) {
        Set<String> privates = new HashSet<>();
        Set<String> statics = new HashSet<>();
        Map<String, String> callers = new HashMap<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                if ((access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)) == Opcodes.ACC_PRIVATE
                        && method.indexOf('$') < 0) {
                    privates.add(method + descriptor);
                } else if ((access & Opcodes.ACC_STATIC) != 0 && method.indexOf('$') < 0) {
                    statics.add(method + descriptor);
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String callOwner, String called, String calledDescriptor,
                            boolean isInterface) {
                        if (callOwner.equals(owner)) {
                            callers.merge(called + calledDescriptor, method,
                                    (one, other) -> one.equals(other) ? one : "");
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String called, String calledDescriptor, Handle bootstrap,
                            Object... arguments) {
                        for (Object argument : arguments) {
                            if (argument instanceof Handle handle && handle.getOwner().equals(owner)) {
                                callers.put(handle.getName() + handle.getDesc(), "");
                            }
                        }
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        if (value instanceof Handle handle && handle.getOwner().equals(owner)) {
                            callers.put(handle.getName() + handle.getDesc(), "");
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Set<String> found = new HashSet<>();
        callers.forEach((method, caller) -> {
            if (caller.equals("<init>") && privates.contains(method)) {
                found.add(method.substring(0, method.indexOf('(')));
            } else if (caller.equals("<clinit>") && statics.contains(method)) {
                setup.add(method.substring(0, method.indexOf('(')));
            }
        });
        return found;
    }

    private static Set<String> findKeysIn(byte[] bytes, String owner, Set<String> methods) {
        return findKeys(bytes, owner, methods::contains);
    }

    private static boolean isPastLoop(ClassNode node, Site site) {
        MethodNode method = findMethodOf(node, site.call());
        if (method == null) {
            return false;
        }
        Set<LabelNode> behind = new HashSet<>();
        Set<LabelNode> loops = new HashSet<>();
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof LabelNode label) {
                behind.add(label);
            } else if (insn instanceof JumpInsnNode jump && behind.contains(jump.label)) {
                loops.add(jump.label);
            }
        }
        for (AbstractInsnNode back = site.call(); back != null; back = back.getPrevious()) {
            if (back instanceof LabelNode label && loops.contains(label)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> findStaticsElsewhere(byte[] mixed, byte[] original, byte[] running,
            byte @Nullable [] previous) {
        Set<String> owners = findStaticOwners(mixed);
        if (owners.isEmpty()) {
            return owners;
        }
        owners.removeAll(findStaticOwners(original));
        owners.removeAll(findStaticOwners(running));
        if (previous != null) {
            owners.removeAll(findStaticOwners(previous));
        }
        return owners;
    }

    private static Set<String> findStaticOwners(byte[] bytes) {
        Set<String> owners = new LinkedHashSet<>();
        String own = new ClassReader(bytes).getClassName();
        visitStaticStores(bytes, (owner, field) -> {
            if (!owner.equals(own) && !owner.startsWith("java/") && !isGameClass(owner)) {
                owners.add(owner);
            }
        });
        return owners;
    }

    private static Set<String> findStaticStores(byte[] bytes, String of) {
        Set<String> fields = new HashSet<>();
        visitStaticStores(bytes, (owner, field) -> {
            if (owner.equals(of)) {
                fields.add(field);
            }
        });
        return fields;
    }

    private static void visitStaticStores(byte[] bytes, BiConsumer<String, String> store) {
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String method, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                return !method.equals("<clinit>") ? null : new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                        if (opcode == Opcodes.PUTSTATIC) {
                            store.accept(owner, field + fieldDescriptor);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private static Set<String> findKeys(byte[] bytes, String owner, Predicate<String> read) {
        Set<String> keys = new LinkedHashSet<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public @Nullable MethodVisitor visitMethod(int access, String method, String descriptor,
                    @Nullable String signature, String @Nullable [] exceptions) {
                if (!read.test(findMoment(method))) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String callOwner, String called, String calledDescriptor,
                            boolean isInterface) {
                        String key = ChangedStatics.makeKey(called);
                        if (callOwner.equals(owner) && !key.equals(called) && !key.startsWith(OWN)) {
                            keys.add(key + calledDescriptor);
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String called, String calledDescriptor, Handle bootstrap,
                            Object... arguments) {
                        String key = ChangedStatics.makeKey(called);
                        if (HandlerGuards.isSite(bootstrap) && !key.equals(called) && !key.startsWith(OWN)) {
                            boolean isStatic = arguments.length > 1 && Integer.valueOf(1).equals(arguments[1]);
                            keys.add(key + (isStatic ? calledDescriptor
                                    : "(" + calledDescriptor.substring(calledDescriptor.indexOf(';') + 1)));
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return keys;
    }

    private static void visitInOrder(Map<String, Site> calls, ClassNode node, BiConsumer<String, Site> each) {
        List<Map.Entry<String, Site>> ordered = new ArrayList<>(calls.entrySet());
        ordered.sort(Comparator.comparingInt((Map.Entry<String, Site> entry) ->
                entry.getValue().moment().equals("<init>") ? 0 : 1).thenComparingInt(entry -> indexOf(node,
                entry.getValue().call())));
        ordered.forEach(entry -> each.accept(entry.getKey(), entry.getValue()));
    }

    @SuppressWarnings("ReferenceEquality")
    private static int indexOf(ClassNode node, MethodInsnNode call) {
        for (MethodNode method : node.methods) {
            int at = 0;
            for (AbstractInsnNode insn : method.instructions) {
                if (insn == call) {
                    return at;
                }
                at++;
            }
        }
        return Integer.MAX_VALUE;
    }

    static boolean isWhole(ClassNode node, InsnList code) {
        MethodNode alone = new MethodNode(Opcodes.ACC_PRIVATE, "alone", "()V", null, null);
        Map<LabelNode, LabelNode> labels = new HashMap<>();
        for (AbstractInsnNode insn : code) {
            if (insn instanceof LabelNode label) {
                labels.put(label, new LabelNode());
            }
        }
        alone.maxLocals = 1;
        for (AbstractInsnNode insn : code) {
            if (insn instanceof VarInsnNode variable) {
                alone.maxLocals = Math.max(alone.maxLocals, variable.var + 2);
            }
            alone.instructions.add(insn.clone(labels));
        }
        alone.instructions.add(new InsnNode(Opcodes.RETURN));
        alone.maxStack = 2 * alone.instructions.size();
        try {
            new Analyzer<>(new BasicVerifier()).analyze(node.name, alone);
            return true;
        } catch (AnalyzerException | RuntimeException e) {
            LOGGER.warn("[Hotwire] a hook of {} is not run again, as the code made for it does not stand alone: {}",
                    node.name, e.getMessage());
            return false;
        }
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isBeforeOwnStatics(ClassNode node, Site site) {
        MethodNode moment = site.moment().equals("<clinit>") ? findMethodOf(node, site.call()) : null;
        if (moment == null) {
            return false;
        }
        for (AbstractInsnNode insn : moment.instructions) {
            if (insn == site.call()) {
                return true;
            }
            if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                    && put.owner.equals(node.name)) {
                return false;
            }
        }
        return false;
    }

    @SuppressWarnings("ReferenceEquality")
    private static boolean isBeforeStart(ClassNode node, Site site) {
        if (!site.moment().equals("<init>")) {
            return false;
        }
        MethodNode moment = findMethodOf(node, site.call());
        if (moment == null) {
            return false;
        }
        boolean passed = false;
        for (AbstractInsnNode insn : moment.instructions) {
            if (insn == site.call()) {
                passed = true;
            } else if (insn instanceof MethodInsnNode call && call.owner.contains("/loader/impl/game/")
                    && call.name.startsWith("start")) {
                return passed;
            }
        }
        return false;
    }

    private static Map<String, Site> findCalls(ClassNode node, Set<String> once) {
        Map<String, Site> calls = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (!method.name.equals("<init>") && !method.name.equals("<clinit>")
                    && !once.contains(findMoment(method.name))) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name) && isHandler(call.desc)) {
                    calls.putIfAbsent(ChangedStatics.makeKey(call.name) + call.desc, new Site(findMoment(method.name), call));
                }
            }
        }
        return calls;
    }

    private static @Nullable InsnList buildInvocation(ClassNode node, Site site, MethodNode handler,
            Set<String> finals, StringBuilder why) {
        MethodInsnNode call = site.call();
        Type[] arguments = Type.getArgumentTypes(call.desc);
        int callback = -1;
        for (int index = 0; index < arguments.length && callback < 0; index++) {
            if (arguments[index].getInternalName().startsWith(CALLBACK)) {
                callback = index;
            }
        }
        if (callback < 0) {
            why.append("it takes no callback");
            return null;
        }
        int[] captured = findCapturedSlots(call, arguments.length - callback - 1);
        MethodNode moment = findMethodOf(node, call);
        InsnList insns = new InsnList();
        InsnList loads = new InsnList();
        Set<Integer> recomputed = new LinkedHashSet<>();
        int slot = (handler.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;

        int momentSlot = 1;

        Map<Integer, FieldInsnNode> storedArguments = moment != null && moment.name.equals("<init>")
                ? StoredArguments.findStoredArguments(node, moment, finals) : Map.of();
        for (int index = 0; index < arguments.length; index++) {
            boolean read = ClassNodes.isSlotRead(handler, slot);
            FieldInsnNode capturedField = index > callback && captured != null
                    ? storedArguments.get(captured[index - callback - 1]) : null;
            FieldInsnNode stored = read && index < callback && moment != null && moment.name.equals("<init>")
                    ? StoredArguments.findStoredField(node, moment, momentSlot, arguments[index], finals) : null;
            if (index == callback) {
                String type = arguments[index].getInternalName();
                loads.add(new TypeInsnNode(Opcodes.NEW, type));
                loads.add(new InsnNode(Opcodes.DUP));
                loads.add(new LdcInsnNode(site.moment()));
                loads.add(new InsnNode(Opcodes.ICONST_0));
                loads.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, type, "<init>", "(Ljava/lang/String;Z)V",
                        false));
            } else if (!read) {
                loads.add(ClassNodes.makeDefault(arguments[index]));
            } else if (stored != null) {
                loads.add(new VarInsnNode(Opcodes.ALOAD, 0));
                loads.add(new FieldInsnNode(Opcodes.GETFIELD, stored.owner, stored.name, stored.desc));
            } else if (capturedField != null) {
                loads.add(new VarInsnNode(Opcodes.ALOAD, 0));
                loads.add(new FieldInsnNode(Opcodes.GETFIELD, capturedField.owner, capturedField.name,
                        capturedField.desc));
            } else if (index > callback && captured != null) {
                int local = captured[index - callback - 1];
                recomputed.add(local);
                loads.add(new VarInsnNode(arguments[index].getOpcode(Opcodes.ILOAD), local));
            } else if (index < callback && moment != null && arguments[index].getSort() >= Type.ARRAY
                    && StartArguments.has(node.name + "." + site.moment() + moment.desc, index)) {
                loads.add((handler.access & Opcodes.ACC_STATIC) != 0 ? new InsnNode(Opcodes.ACONST_NULL)
                        : new VarInsnNode(Opcodes.ALOAD, 0));
                loads.add(new LdcInsnNode(node.name + "." + site.moment() + moment.desc));
                loads.add(new LdcInsnNode(index));
                loads.add(new MethodInsnNode(Opcodes.INVOKESTATIC, START_ARGUMENTS, "get",
                        "(Ljava/lang/Object;Ljava/lang/String;I)Ljava/lang/Object;", false));
                loads.add(new TypeInsnNode(Opcodes.CHECKCAST, arguments[index].getInternalName()));
            } else {
                why.append("argument ").append(index).append(" (").append(arguments[index].getClassName())
                        .append(") is read and no final field of the ")
                        .append(moment == null ? "moment, which was not found" : moment.name).append(" holds it");
                return null;
            }
            slot += arguments[index].getSize();
            if (index < callback) {
                momentSlot += arguments[index].getSize();
            }
        }
        if (!recomputed.isEmpty()) {
            Map<Integer, FieldInsnNode> stored = moment != null && moment.name.equals("<init>")
                    ? StoredArguments.findStoredArguments(node, moment, finals) : Map.of();
            InsnList statements = moment == null ? null : FieldInitializers.copyStoring(node, moment, call, recomputed,
                    stored.keySet());
            if (statements == null) {
                why.append("a local it captured cannot be computed again");
                return null;
            }
            StoredArguments.readStoredArguments(statements, stored);
            insns.add(statements);
        }
        if (call.getOpcode() != Opcodes.INVOKESTATIC) {
            insns.add(new VarInsnNode(Opcodes.ALOAD, 0));
        }
        insns.add(loads);
        insns.add(new MethodInsnNode(call.getOpcode(), call.owner, call.name, call.desc, call.itf));
        return insns;
    }

    private static int @Nullable [] findCapturedSlots(MethodInsnNode call, int count) {
        int[] slots = new int[count];
        AbstractInsnNode at = call;
        for (int index = count - 1; index >= 0; index--) {
            at = at.getPrevious();
            while (at instanceof LabelNode || at instanceof LineNumberNode) {
                at = at.getPrevious();
            }
            if (!(at instanceof VarInsnNode load) || load.getOpcode() < Opcodes.ILOAD
                    || load.getOpcode() > Opcodes.ALOAD) {
                return null;
            }
            slots[index] = load.var;
        }
        return slots;
    }

    private static @Nullable MethodNode findMethodOf(ClassNode node, AbstractInsnNode insn) {
        for (MethodNode method : node.methods) {
            if (method.instructions.contains(insn)) {
                return method;
            }
        }
        return null;
    }

    private static @Nullable Site findCallOutsideStatics(ClassNode node, String key, Set<String> once) {
        Site found = null;
        for (MethodNode method : node.methods) {
            boolean moment = method.name.equals("<init>") || once.contains(findMoment(method.name));
            if (!moment && !method.name.equals("<clinit>")) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)
                        && (ChangedStatics.makeKey(call.name) + call.desc).equals(key)) {
                    if (!moment) {
                        return null;
                    }
                    found = found != null ? found : new Site(findMoment(method.name), call);
                }
            }
        }
        return found;
    }

    static @Nullable String findUnsetRead(ClassNode now, MethodNode handler, Set<String> ownFields, Set<String> ran) {
        Set<String> written = new HashSet<>();
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTFIELD
                    && put.owner.equals(now.name)) {
                written.add(put.name);
            }
        }
        for (AbstractInsnNode insn : handler.instructions) {
            if (!(insn instanceof FieldInsnNode get) || get.getOpcode() != Opcodes.GETFIELD
                    || !get.owner.equals(now.name) || ownFields.contains(get.name) || written.contains(get.name)
                    || !(get.desc.startsWith("L") || get.desc.startsWith("["))) {
                continue;
            }
            boolean byHandlersOnly = true;
            boolean set = false;
            for (MethodNode method : now.methods) {
                if (!writes(method, now.name, get.name)) {
                    continue;
                }
                set = true;
                byHandlersOnly &= isHandler(method.desc) && !ran.contains(method.name);
            }
            if (set && byHandlersOnly) {
                return get.name;
            }
        }
        return null;
    }

    private static boolean writes(MethodNode method, String owner, String field) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTFIELD && put.owner.equals(owner)
                    && put.name.equals(field)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> findStaticWrites(MethodNode handler) {
        Set<String> written = new TreeSet<>();
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC) {
                written.add(put.owner.replace('/', '.') + "." + put.name);
            }
        }
        return written;
    }

    static boolean isHandler(String descriptor) {
        return descriptor.contains("L" + CALLBACK) && descriptor.endsWith(")V");
    }

    private static MethodNode makeMethod(int access, String name, InsnList body) {
        MethodNode method = new MethodNode(access, name, "()V", null, null);
        method.instructions.add(body);
        method.instructions.add(new InsnNode(Opcodes.RETURN));
        return method;
    }
}
