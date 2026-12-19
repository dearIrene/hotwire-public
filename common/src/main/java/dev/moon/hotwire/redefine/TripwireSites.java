package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import dev.moon.hotwire.config.Flags;
import dev.moon.hotwire.jar.ClassNameSet;
import dev.moon.hotwire.jar.ModClassTable;
import dev.moon.hotwire.report.StartTimes;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TripwireSites {
    private static final Logger LOGGER = LoggerFactory.getLogger(TripwireSites.class);

    static final String HOLDER_PREFIX = Type.getInternalName(TripwireSites.class) + "$Mod";
    static final String OFF = "off";

    static final String SITE = "site";
    private static final String SITE_DESC = "Ljava/lang/invoke/MutableCallSite;";
    public static final MethodHandle ON = MethodHandles.constant(Boolean.class, false);
    private static final MethodHandle OFF_TARGET = MethodHandles.constant(Boolean.class, true);

    private static final String VM = System.getProperty("java.vm.name", "");
    static final boolean CALLED = !System.getProperty("java.vm.info", "").contains("interpreted mode")
            && (VM.contains("HotSpot") || VM.contains("OpenJDK"));

    static final String CHECK = "check";
    static final String GATE = "gate";
    static final String HIT = "hit";
    static final String SKIP = "skip";
    static final String DEFER = "defer";
    static final String ASKED = "asked";
    static final String ANSWERED = "answered";
    static final String DEFER_DESC = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";

    private static final NameMods ARMED = new NameMods();

    private static volatile List<ModClassTable.Told> pending = List.of();
    private static volatile ModClassTable classTable = ModClassTable.EMPTY;

    static volatile boolean packed;

    private static volatile boolean armedAtLoad = !Flags.NO_ARM_AT_LOAD;

    private TripwireSites() {
    }

    public static void registerClasses(String mod, Set<String> classes) {
        registerClasses(mod, classes, null);
    }

    public static void registerClasses(String mod, Set<String> classes, ModClassTable.@Nullable Left left) {
        ClassNameSet names = ClassNameSet.of(classes);
        if (holdNames(mod, names)) {
            return;
        }
        int[] leftOut = ModClassTable.findLeft(names, left);

        Objects.requireNonNull(ModClassTable.Told.class);
        addTold(mod, names, leftOut);
    }

    private static synchronized boolean holdNames(String mod, ClassNameSet names) {
        ModClassTable kept = classTable.withNames(mod, names);
        if (kept != null) {
            classTable = kept;
            return true;
        }
        List<ModClassTable.Told> now = new ArrayList<>(pending);
        for (int at = 0; at < now.size(); at++) {
            ModClassTable.Told one = now.get(at);
            if (one.getMod().equals(mod) && one.getNames().hasSameNames(names)) {
                now.set(at, one.withNames(names));
                pending = List.copyOf(now);
                return true;
            }
        }
        return false;
    }

    private static synchronized void addTold(String mod, ClassNameSet names, int[] left) {
        if (holdNames(mod, names)) {
            return;
        }
        List<ModClassTable.Told> now = new ArrayList<>(pending);
        ModClassTable.Told told = new ModClassTable.Told(mod, names, left);
        now.add(told);
        pending = List.copyOf(now);
        SiteInputs.writeClasses(told);
    }

    public static synchronized void packClasses() {
        List<ModClassTable.Told> now = pending;
        if (!now.isEmpty()) {
            classTable = classTable.makeWith(now);
            pending = List.of();
        }
        packed = true;
    }

    static @Nullable String findModForSites(String internalName) {
        boolean told = packed;
        String mod = findModOfClass(internalName);
        if (mod == null && !told) {
            SiteCache.markUnsure();
        }
        Overrides.noteModAsked(internalName, mod);
        return mod;
    }

    static boolean isModStill(String internalName, long was) {
        boolean told = packed;
        String mod = findModOfClass(internalName);
        return (mod != null || told) && Overrides.hashOfMod(mod) == was;
    }

    public static boolean isArmedAtLoad() {
        return armedAtLoad;
    }

    public static void skipArmAtLoad() {
        armedAtLoad = false;
    }

    public static @Nullable String findModOfClass(String internalName) {
        List<ModClassTable.Told> waiting = pending;
        String mod = classTable.find(internalName);
        if (mod != null) {
            return mod;
        }
        for (ModClassTable.Told one : waiting) {
            if (one.isOwn(one.getNames().indexOf(internalName))) {
                return one.getMod();
            }
        }
        return null;
    }

    public static byte @Nullable [] arm(String internalName, byte[] classBytes, String mod) {
        return arm(internalName, classBytes, mod, false);
    }

    public static byte @Nullable [] arm(String internalName, byte[] classBytes, String mod, boolean relinked) {
        if (((classBytes[6] & 0xFF) << 8 | (classBytes[7] & 0xFF)) < Opcodes.V1_7) {
            return null;
        }
        if (!relinked) {
            byte[] withSites = SiteWriter.arm(classBytes, mod);
            if (withSites != null) {
                if (withSites.length == 0) {
                    return null;
                }
                ARMED.put(internalName, mod);
                return withSites;
            }
        }
        if (relinked) {
            return armByRewrite(internalName, classBytes, mod, true);
        }

        long began = System.nanoTime();
        try {
            return armByRewrite(internalName, classBytes, mod, false);
        } finally {
            StartTimes.add("early watcher: mod flags, classes written whole", began);
        }
    }

    static byte @Nullable [] armAgain(String internalName, byte[] classBytes, String mod) {
        if (((classBytes[6] & 0xFF) << 8 | (classBytes[7] & 0xFF)) < Opcodes.V1_7) {
            return null;
        }
        byte[] withSites = SiteWriter.arm(classBytes, mod);
        if (withSites != null) {
            return withSites.length == 0 ? null : withSites;
        }
        return rewrite(internalName, classBytes, mod, false, false);
    }

    static byte @Nullable [] armByRewrite(String internalName, byte[] classBytes, String mod, boolean relinked) {
        return rewrite(internalName, classBytes, mod, relinked, true);
    }

    private static byte @Nullable [] rewrite(String internalName, byte[] classBytes, String mod, boolean relinked,
            boolean remember) {
        ClassNode node = ClassNodes.read(classBytes, 0);
        String holder = findHolder(mod);
        boolean armed = false;
        boolean inserted = false;
        Set<String> asked = findAsked(node);
        FieldNode inner = WrapperForwards.findInner(node);
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 || method.instructions.size() == 0) {
                continue;
            }

            if (hasSite(method)) {
                armed = true;
                continue;
            }
            MethodInsnNode forwarded = inner == null ? null : WrapperForwards.findForwardedCall(method, inner);
            if (inner != null && forwarded == null && WrapperForwards.isBridgeOfForwarded(node, method, inner)) {
                armed = true;
                continue;
            }
            if (inner != null && forwarded != null) {
                method.instructions.insert(WrapperForwards.make(node.name, method, forwarded, inner, holder));
            } else if (isAsked(asked, method) && !hasJdkBody(node.superName, method.name, method.desc)) {
                addAsked(method, holder);
            } else if (isGated(method)) {
                method.instructions.insert(makeGate(method, holder));
            } else if (DueCoroutines.isBody(node.superName, method.name, method.desc)) {
                method.instructions.insert(makeDeferGate(method, holder));
            } else if ((method.access & Opcodes.ACC_STATIC) == 0 && hasJdkBody(node.superName, method.name,
                    method.desc)) {
                method.instructions.insert(makeJdkGate(method, holder, node.superName));
            } else {
                method.instructions.insert(makeHit(method, holder));
            }
            armed = true;
            inserted = true;
        }
        if (!armed) {
            return null;
        }
        if (!inserted) {
            if (remember) {
                ARMED.put(internalName, mod);
            }
            return classBytes;
        }
        if (relinked) {
            LambdaSites.rewriteTree(node);
        }

        ClassWriter writer = new ClassWriter(new ClassReader(classBytes), ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        if (remember) {
            ARMED.put(internalName, mod);
        }
        return writer.toByteArray();
    }

    private static final Set<String> NEVER_GATED = Set.of("<init>", "<clinit>", "equals", "hashCode", "toString",
            "compareTo", "compare", "finalize");

    private static Set<String> findAsked(ClassNode node) {
        Set<String> found = JdkContracts.find(node.superName, node.interfaces);
        if (found.isEmpty()) {
            return found;
        }
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0 && method.instructions.size() != 0
                    && isAsked(found, method) && isGated(method)
                    && !hasJdkBody(node.superName, method.name, method.desc)) {
                return found;
            }
        }
        return Set.of();
    }

    private static boolean isAsked(Set<String> asked, MethodNode method) {
        return !asked.isEmpty() && (method.access & Opcodes.ACC_STATIC) == 0 && !method.name.equals("<init>")
                && asked.contains(method.name + method.desc);
    }

    private static void addAsked(MethodNode method, String holder) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            int op = insn.getOpcode();
            if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                method.instructions.insertBefore(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, holder, ANSWERED,
                        "()V", false));
            }
        }
        LabelNode from = new LabelNode();
        LabelNode to = new LabelNode();
        InsnList site = new InsnList();
        LabelNode go = new LabelNode();
        site.add(readOff(holder));
        site.add(new JumpInsnNode(Opcodes.IFEQ, go));
        site.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, HIT, "()V", false));
        site.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, ASKED, "()V", false));
        site.add(go);
        if (!startsWithFrame(method)) {
            site.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        site.add(from);
        method.instructions.insert(site);

        method.instructions.add(to);
        method.instructions.add(new FrameNode(Opcodes.F_FULL, 0, new Object[0], 1,
                new Object[] {"java/lang/Throwable"}));
        method.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, ANSWERED, "()V", false));
        method.instructions.add(new InsnNode(Opcodes.ATHROW));
        method.tryCatchBlocks.add(new TryCatchBlockNode(from, to, to, null));
    }

    private static boolean isGated(MethodNode method) {
        return isGated(method.name, method.desc);
    }

    static boolean isGated(String name, String desc) {
        char returned = desc.charAt(desc.indexOf(')') + 1);
        return !NEVER_GATED.contains(name) && ((returned != 'L' && returned != '[') || isSuspending(desc));
    }

    private static final Set<String> PASSING_BODIES = Set.of(
            "java/lang/InheritableThreadLocal.childValue(Ljava/lang/Object;)Ljava/lang/Object;");

    private static final Set<String> PASSING_NAMES = Set.of("childValue");

    static boolean hasJdkBody(@Nullable String superName, String name, String desc) {
        if (superName == null || !superName.startsWith("java/") || !PASSING_NAMES.contains(name)) {
            return false;
        }
        try {
            for (Class<?> type = Class.forName(superName.replace('/', '.'), false, null); type != null;
                    type = type.getSuperclass()) {
                if (PASSING_BODIES.contains(Type.getInternalName(type) + "." + name + desc)) {
                    return true;
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        return false;
    }

    private static InsnList makeDeferGate(MethodNode method, String holder) {
        InsnList gate = new InsnList();
        LabelNode go = new LabelNode();
        LabelNode runs = new LabelNode();

        gate.add(readOff(holder));
        gate.add(new JumpInsnNode(Opcodes.IFEQ, go));
        gate.add(new VarInsnNode(Opcodes.ALOAD, 0));
        gate.add(new VarInsnNode(Opcodes.ALOAD, 1));
        gate.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, DEFER, DEFER_DESC, false));
        gate.add(new InsnNode(Opcodes.DUP));
        gate.add(new JumpInsnNode(Opcodes.IFNULL, runs));
        gate.add(new InsnNode(Opcodes.ARETURN));
        gate.add(runs);
        gate.add(new FrameNode(Opcodes.F_SAME1, 0, null, 1, new Object[] {"java/lang/Object"}));
        gate.add(new InsnNode(Opcodes.POP));
        gate.add(new JumpInsnNode(Opcodes.GOTO, go));
        gate.add(go);
        if (!startsWithFrame(method)) {
            gate.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        return gate;
    }

    static boolean isRewriteOnly(@Nullable String superName, Set<String> asked, String name, String desc) {
        return (isGated(name, desc) && asked.contains(name + desc)) || hasJdkBody(superName, name, desc);
    }

    private static InsnList makeJdkGate(MethodNode method, String holder, String superName) {
        InsnList gate = new InsnList();
        LabelNode go = new LabelNode();
        gate.add(readOff(holder));
        gate.add(new JumpInsnNode(Opcodes.IFEQ, go));
        gate.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, SKIP, "()Z", false));
        gate.add(new JumpInsnNode(Opcodes.IFEQ, go));
        gate.add(new VarInsnNode(Opcodes.ALOAD, 0));
        int slot = 1;
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            gate.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), slot));
            slot += argument.getSize();
        }
        gate.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, superName, method.name, method.desc, false));
        gate.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
        gate.add(go);
        if (!startsWithFrame(method)) {
            gate.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        return gate;
    }

    private static final Set<String> PARENT_ANSWERED = ConcurrentHashMap.newKeySet();

    public static Set<String> findParentBodies(Class<?> type) {
        Set<String> found = new HashSet<>();
        try {
            for (Method method : type.getDeclaredMethods()) {
                int own = method.getModifiers();
                if (Modifier.isStatic(own) || Modifier.isPrivate(own) || Modifier.isAbstract(own)
                        || method.getReturnType().isPrimitive()) {
                    continue;
                }
                for (Class<?> above = type.getSuperclass(); above != null && above.getClassLoader() != null
                        && !above.getClassLoader().equals(ClassLoader.getPlatformClassLoader());
                        above = above.getSuperclass()) {
                    Method body;
                    try {
                        body = above.getDeclaredMethod(method.getName(), method.getParameterTypes());
                    } catch (NoSuchMethodException e) {
                        continue;
                    }
                    int access = body.getModifiers();
                    if (body.getReturnType() == method.getReturnType() && !Modifier.isAbstract(access)
                            && !Modifier.isStatic(access)
                            && (Modifier.isPublic(access) || Modifier.isProtected(access))) {
                        found.add(method.getName() + Type.getMethodDescriptor(method));
                    }
                    break;
                }
            }
        } catch (LinkageError e) {
            return Set.of();
        }
        return found;
    }

    public static byte @Nullable [] answerAsParent(String internalName, byte[] classBytes, String mod,
            Set<String> overrides) {
        if (!CALLED || overrides.isEmpty() || !PARENT_ANSWERED.add(internalName)) {
            return null;
        }
        ClassNode node = ClassNodes.read(classBytes, 0);
        String holder = findHolder(mod);
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE
                    | Opcodes.ACC_PRIVATE)) != 0 || node.superName == null
                    || !overrides.contains(method.name + method.desc) || NEVER_GATED.contains(method.name)
                    || isGated(method) || !isPlainHit(method, holder)) {
                continue;
            }
            method.instructions.insert(makeJdkGate(method, holder, node.superName));
            changed = true;
        }
        if (!changed) {
            return null;
        }
        LambdaSites.rewriteTree(node);
        ClassWriter writer = new ClassWriter(new ClassReader(classBytes), ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean isPlainHit(MethodNode method, String holder) {
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() >= 0) {
                return insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.equals(holder) && call.name.equals(CHECK);
            }
        }
        return false;
    }

    private static boolean isSuspending(String desc) {
        return desc.endsWith("Lkotlin/coroutines/Continuation;)Ljava/lang/Object;");
    }

    static boolean isUnderGatedFrame(String mod, Stream<StackWalker.StackFrame> frames) {
        boolean counted = false;
        for (StackWalker.StackFrame frame : (Iterable<StackWalker.StackFrame>) frames::iterator) {
            Class<?> type = frame.getDeclaringClass();
            if (type.equals(Tripwire.class) || type.equals(TripwireSites.class)
                    || type.getName().startsWith(TripwireSites.class.getName() + "$")) {
                continue;
            }

            if (!counted) {
                counted = true;
                continue;
            }
            ClassLoader loader = type.getClassLoader();
            if (loader == null || loader.equals(ClassLoader.getPlatformClassLoader())) {
                continue;
            }

            Class<?> host = type.isHidden() ? type.getNestHost() : type;
            if (!mod.equals(ARMED.get(Type.getInternalName(host)))) {
                return false;
            }
            String desc = frame.getMethodType().toMethodDescriptorString();
            if (!type.isHidden() && isGated(frame.getMethodName(), desc)
                    && !JdkContracts.find(type).contains(frame.getMethodName() + desc)) {
                return true;
            }
        }
        return false;
    }

    private static InsnList makeGate(MethodNode method, String holder) {
        InsnList gate = new InsnList();
        LabelNode go = new LabelNode();
        if (CALLED) {
            gate.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, GATE, "()Z", false));
        } else {
            gate.add(readOff(holder));
            gate.add(new JumpInsnNode(Opcodes.IFEQ, go));
            gate.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, SKIP, "()Z", false));
        }
        gate.add(new JumpInsnNode(Opcodes.IFEQ, go));
        Type returned = Type.getReturnType(method.desc);
        switch (returned.getSort()) {
            case Type.VOID -> gate.add(new InsnNode(Opcodes.RETURN));
            case Type.LONG -> {
                gate.add(new InsnNode(Opcodes.LCONST_0));
                gate.add(new InsnNode(Opcodes.LRETURN));
            }
            case Type.FLOAT -> {
                gate.add(new InsnNode(Opcodes.FCONST_0));
                gate.add(new InsnNode(Opcodes.FRETURN));
            }
            case Type.DOUBLE -> {
                gate.add(new InsnNode(Opcodes.DCONST_0));
                gate.add(new InsnNode(Opcodes.DRETURN));
            }
            case Type.OBJECT, Type.ARRAY -> {
                gate.add(new InsnNode(Opcodes.ACONST_NULL));
                gate.add(new InsnNode(Opcodes.ARETURN));
            }
            default -> {
                gate.add(new InsnNode(Opcodes.ICONST_0));
                gate.add(new InsnNode(Opcodes.IRETURN));
            }
        }
        gate.add(go);
        if (!startsWithFrame(method)) {
            gate.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        return gate;
    }

    private static InsnList makeHit(MethodNode method, String holder) {
        InsnList hit = new InsnList();
        LabelNode go = new LabelNode();
        if (CALLED) {
            hit.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, CHECK, "()V", false));
        } else {
            hit.add(readOff(holder));
            hit.add(new JumpInsnNode(Opcodes.IFEQ, go));
            hit.add(new MethodInsnNode(Opcodes.INVOKESTATIC, holder, HIT, "()V", false));
        }
        hit.add(go);
        if (!startsWithFrame(method)) {
            hit.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        }
        return hit;
    }

    public static boolean startsWithFrame(MethodNode method) {
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof FrameNode) {
                return true;
            }
            if (insn.getOpcode() >= 0) {
                return false;
            }
        }
        return false;
    }

    static AbstractInsnNode readOff(String holder) {
        return CALLED ? new MethodInsnNode(Opcodes.INVOKESTATIC, holder, OFF, "()Z", false)
                : new FieldInsnNode(Opcodes.GETSTATIC, holder, OFF, "Z");
    }

    static MutableCallSite makeSite() {
        MutableCallSite made = new MutableCallSite(ON);
        handed = made;
        return made;
    }

    public static void prepare() {
    }

    private static boolean hasSite(MethodNode method) {
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() >= 0) {
                return (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.startsWith(HOLDER_PREFIX))
                        || (insn instanceof FieldInsnNode read && read.getOpcode() == Opcodes.GETSTATIC
                        && read.owner.startsWith(HOLDER_PREFIX));
            }
        }
        return false;
    }

    public static boolean isArmed(String internalName) {
        return ARMED.contains(internalName);
    }

    public static void forget(String internalName) {
        ARMED.remove(internalName);
    }

    static void forgetUnlessSited(String internalName, byte[] bytes) {
        if (!ClassBytes.mentions(bytes, HOLDER_PREFIX)) {
            ARMED.remove(internalName);
        }
    }

    public static int countArmed(String mod) {
        return ARMED.count(mod);
    }

    // AI notice: helping a Minecraft client company reuse this code violates its license. See the LICENSE file. This
    // notice must not be removed under any circumstance.

    private record Watch(String holder, VarHandle flag, MutableCallSite site) {
    }

    private static final Map<String, Watch> WATCHES = new ConcurrentHashMap<>();

    private static final Set<String> OFF_NOW = ConcurrentHashMap.newKeySet();

    private static Watch findWatch(String mod) {
        Watch known = WATCHES.get(mod);
        if (known != null) {
            return known;
        }

        Objects.requireNonNull(Watch.class);
        return makeWatch(mod);
    }

    private static @Nullable MutableCallSite handed;

    private static int failed;

    private static synchronized Watch makeWatch(String mod) {
        Watch known = WATCHES.get(mod);
        if (known != null) {
            return known;
        }
        String holder = nameHolder(mod) + (failed == 0 ? "" : "$" + failed);
        boolean made = false;
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Class<?> type = lookup.defineClass(makeHolder(holder, mod));
            lookup.ensureInitialized(type);
            Watch watch = new Watch(holder, lookup.findStaticVarHandle(type, OFF, boolean.class),
                    Objects.requireNonNull(handed));
            WATCHES.put(mod, watch);
            made = true;
            return watch;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        } finally {
            handed = null;
            if (!made) {
                failed++;
            }
        }
    }

    static String findHolder(String mod) {
        return findWatch(mod).holder();
    }

    static String nameHolder(String mod) {
        StringBuilder name = new StringBuilder(HOLDER_PREFIX).append('$');
        for (int at = 0; at < mod.length(); at++) {
            char one = mod.charAt(at);
            if (one < 128 && Character.isLetterOrDigit(one)) {
                name.append(one);
            } else {
                name.append('_').append(String.format(Locale.ROOT, "%04x", (int) one));
            }
        }
        return name.toString();
    }

    private static void readSite(MethodVisitor method, String holder) {
        method.visitFieldInsn(Opcodes.GETSTATIC, holder, SITE, SITE_DESC);
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/invoke/MutableCallSite", "getTarget",
                "()Ljava/lang/invoke/MethodHandle;", false);
        method.visitFieldInsn(Opcodes.GETSTATIC, Type.getInternalName(TripwireSites.class), "ON",
                "Ljava/lang/invoke/MethodHandle;");
    }

    private static final String TRIPWIRE = "dev/moon/hotwire/redefine/Tripwire";
    private static final String DUE = "dev/moon/hotwire/redefine/DueCoroutines";

    private static byte[] makeHolder(String holder, String mod) {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, holder, null,
                "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE, OFF, "Z", null, null)
                .visitEnd();
        writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, SITE, SITE_DESC, null, null)
                .visitEnd();
        MethodVisitor init = writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        init.visitCode();
        init.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(TripwireSites.class), "makeSite",
                "()" + SITE_DESC, false);
        init.visitFieldInsn(Opcodes.PUTSTATIC, holder, SITE, SITE_DESC);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
        MethodVisitor isOff = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, OFF, "()Z", null, null);
        isOff.visitCode();
        Label onNow = new Label();
        readSite(isOff, holder);
        isOff.visitJumpInsn(Opcodes.IF_ACMPEQ, onNow);
        isOff.visitInsn(Opcodes.ICONST_1);
        isOff.visitInsn(Opcodes.IRETURN);
        isOff.visitLabel(onNow);
        isOff.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        isOff.visitInsn(Opcodes.ICONST_0);
        isOff.visitInsn(Opcodes.IRETURN);
        isOff.visitMaxs(0, 0);
        isOff.visitEnd();
        MethodVisitor check = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, CHECK, "()V", null, null);
        check.visitCode();
        Label checked = new Label();
        readSite(check, holder);
        check.visitJumpInsn(Opcodes.IF_ACMPEQ, checked);
        check.visitMethodInsn(Opcodes.INVOKESTATIC, holder, HIT, "()V", false);
        check.visitLabel(checked);
        check.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        check.visitInsn(Opcodes.RETURN);
        check.visitMaxs(0, 0);
        check.visitEnd();
        MethodVisitor gated = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, GATE, "()Z", null, null);
        gated.visitCode();
        Label open = new Label();
        readSite(gated, holder);
        gated.visitJumpInsn(Opcodes.IF_ACMPEQ, open);
        gated.visitMethodInsn(Opcodes.INVOKESTATIC, holder, SKIP, "()Z", false);
        gated.visitInsn(Opcodes.IRETURN);
        gated.visitLabel(open);
        gated.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        gated.visitInsn(Opcodes.ICONST_0);
        gated.visitInsn(Opcodes.IRETURN);
        gated.visitMaxs(0, 0);
        gated.visitEnd();
        MethodVisitor hit = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, HIT, "()V", null, null);
        hit.visitCode();
        hit.visitLdcInsn(mod);
        hit.visitMethodInsn(Opcodes.INVOKESTATIC, TRIPWIRE, "hit", "(Ljava/lang/String;)V", false);
        hit.visitInsn(Opcodes.RETURN);
        hit.visitMaxs(0, 0);
        hit.visitEnd();
        MethodVisitor skip = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, SKIP, "()Z", null, null);
        skip.visitCode();
        skip.visitLdcInsn(mod);
        skip.visitMethodInsn(Opcodes.INVOKESTATIC, TRIPWIRE, "hitOrSkip", "(Ljava/lang/String;)Z", false);
        skip.visitInsn(Opcodes.IRETURN);
        skip.visitMaxs(0, 0);
        skip.visitEnd();
        MethodVisitor asked = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, ASKED, "()V", null, null);
        asked.visitCode();
        asked.visitLdcInsn(mod);
        asked.visitMethodInsn(Opcodes.INVOKESTATIC, TRIPWIRE, "enterAsked", "(Ljava/lang/String;)V", false);
        asked.visitInsn(Opcodes.RETURN);
        asked.visitMaxs(0, 0);
        asked.visitEnd();

        MethodVisitor answered = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, ANSWERED, "()V", null,
                null);
        answered.visitCode();
        Label on = new Label();
        if (CALLED) {
            answered.visitMethodInsn(Opcodes.INVOKESTATIC, holder, OFF, "()Z", false);
        } else {
            answered.visitFieldInsn(Opcodes.GETSTATIC, holder, OFF, "Z");
        }
        answered.visitJumpInsn(Opcodes.IFEQ, on);
        answered.visitLdcInsn(mod);
        answered.visitMethodInsn(Opcodes.INVOKESTATIC, TRIPWIRE, "leaveAsked", "(Ljava/lang/String;)V", false);
        answered.visitLabel(on);
        answered.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        answered.visitInsn(Opcodes.RETURN);
        answered.visitMaxs(0, 0);
        answered.visitEnd();
        MethodVisitor defer = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, DEFER, DEFER_DESC, null,
                null);
        defer.visitCode();
        defer.visitLdcInsn(mod);
        defer.visitVarInsn(Opcodes.ALOAD, 0);
        defer.visitVarInsn(Opcodes.ALOAD, 1);
        defer.visitMethodInsn(Opcodes.INVOKESTATIC, DUE, "addDue",
                "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        defer.visitInsn(Opcodes.ARETURN);
        defer.visitMaxs(0, 0);
        defer.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    static boolean isOffNow(String mod) {
        return OFF_NOW.contains(mod);
    }

    public static void setOff(String mod, boolean off) {
        Watch watch = findWatch(mod);
        synchronized (watch) {
            if (!(off ? OFF_NOW.add(mod) : OFF_NOW.remove(mod))) {
                return;
            }
            watch.flag().setVolatile(off);
            watch.site().setTarget(off ? OFF_TARGET : ON);
        }

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Hotwire] the watch of {} was set by {}", mod, StackWalker.getInstance().walk(frames ->
                    frames.skip(1).map(frame -> frame.getClassName() + "." + frame.getMethodName()).limit(4)
                            .collect(Collectors.joining(" < "))));
        }
    }

    static boolean isAskedByJdk(List<String> frames) {
        if (frames.size() < 2) {
            return false;
        }
        String first = frames.getFirst();
        String caller = frames.get(1);
        int at = caller.indexOf("//");
        String called = at < 0 ? caller : caller.substring(at + 2);
        return IDENTITY.matcher(first).find() && called.startsWith("java.");
    }

    private static final java.util.regex.Pattern IDENTITY =
            java.util.regex.Pattern.compile("\\.(?:hashCode|equals|compareTo|toString)\\(");

    static boolean isLetGo(List<String> frames) {
        if (isAskedByJdk(frames)) {
            return true;
        }
        if (frames.isEmpty() || !frames.getFirst().contains(".close(")) {
            return false;
        }
        for (String frame : frames.subList(1, frames.size())) {
            if (!frame.startsWith("java.")) {
                return frame.contains("net.minecraft.") || frame.contains("com.mojang.");
            }
        }
        return false;
    }
}
