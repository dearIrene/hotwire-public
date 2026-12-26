package dev.moon.hotwire.redefine;

import dev.moon.hotwire.classfile.ClassNodes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class ClassSplit {
    private static final String BOOTSTRAP = "Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
            + "Ljava/lang/invoke/MethodType;";
    static final Handle METHOD = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkMethod",
            "(" + BOOTSTRAP + ")Ljava/lang/invoke/CallSite;", false);
    static final Handle FIELD = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkField",
            "(" + BOOTSTRAP + "ILjava/lang/String;)Ljava/lang/invoke/CallSite;", false);
    private static final Handle LAMBDA = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkSplitLambda",
            "(" + BOOTSTRAP + "Ljava/lang/invoke/MethodType;Ljava/lang/String;Ljava/lang/String;"
                    + "Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false);
    private static final Handle SUPER = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkSuperCall",
            "(" + BOOTSTRAP + "Ljava/lang/Class;)Ljava/lang/invoke/CallSite;", false);
    static final Handle INHERITED = new Handle(Opcodes.H_INVOKESTATIC, Live.NAME, "linkInherited",
            "(" + BOOTSTRAP + "Ljava/lang/Class;I)Ljava/lang/invoke/CallSite;", false);
    private static final String METAFACTORY = "java/lang/invoke/LambdaMetafactory";

    @SuppressWarnings("ArrayRecordComponent")
    public record Result(byte[] target, byte[] sidecar, List<String> moved, List<String> stubbed, Set<String> ducks,
            byte @Nullable [] fieldHolder, Set<String> movedInstance, boolean rehashes) {
    }

    private static final Set<String> HASHING = Set.of("hashCode()I", "equals(Ljava/lang/Object;)Z");

    final String target;
    final String sidecar;
    private final Set<String> addedFields;

    private final Function<String, Set<String>> addedElsewhere;
    private final Map<String, MethodNode> addedMethods;

    private final Set<String> declared;

    private final Set<String> stillFinal;

    private final Set<String> writtenFinals;
    private final Set<String> writtenInPlace;

    private final List<FieldNode> runningFields;

    private final @Nullable String superName;
    private final Function<String, byte @Nullable []> classBytes;
    private @Nullable Set<String> protectedStatics;

    private ClassSplit(String target, Set<String> addedFields, Function<String, Set<String>> addedElsewhere,
            Map<String, MethodNode> addedMethods, Set<String> declared, Set<String> stillFinal,
            Set<String> writtenFinals, Set<String> writtenInPlace, List<FieldNode> runningFields,
            @Nullable String superName, Function<String, byte @Nullable []> classBytes) {
        this.runningFields = runningFields;
        this.superName = superName;
        this.classBytes = classBytes;
        this.target = target;
        this.sidecar = target + "$hotwire";
        this.addedFields = addedFields;
        this.addedElsewhere = addedElsewhere;
        this.addedMethods = addedMethods;
        this.declared = declared;
        this.stillFinal = stillFinal;
        this.writtenFinals = writtenFinals;
        this.writtenInPlace = writtenInPlace;
    }

    static Result split(byte[] runningBytes, byte[] mixedBytes) throws SplitException {
        return split(runningBytes, mixedBytes, name -> null, name -> null, Set.of(), Set.of(), name -> Set.of());
    }

    static Result split(byte[] runningBytes, byte[] mixedBytes, Function<String, byte @Nullable []> classBytes,
            Function<String, byte @Nullable []> mixedOf, Set<String> batchDucks, Set<String> batchMoved,
            Function<String, Set<String>> addedElsewhere) throws SplitException {
        ClassNode running = read(runningBytes);
        byte[] matched = GeneratedNames.matchRunning(runningBytes, mixedBytes);
        ClassNode mixed = read(matched);
        if (!running.name.equals(mixed.name)) {
            throw new SplitException(running.name + " was mixed as " + mixed.name);
        }
        if (!Objects.equals(running.superName, mixed.superName)) {
            throw new SplitException(running.name.replace('/', '.') + " has another parent class, which it takes only as"
                    + " the game starts", true);
        }
        Set<String> runningFields = new HashSet<>();
        running.fields.forEach(f -> runningFields.add(f.name + f.desc));
        Set<String> runningMethods = new HashSet<>();
        Set<String> runningStatic = new HashSet<>();
        running.methods.forEach(m -> {
            runningMethods.add(m.name + m.desc);
            if ((m.access & Opcodes.ACC_STATIC) != 0) {
                runningStatic.add(m.name + m.desc);
            }
        });

        Set<String> runningBodiless = new HashSet<>();
        Set<String> runningNative = new HashSet<>();
        for (MethodNode method : running.methods) {
            if ((method.access & Opcodes.ACC_ABSTRACT) != 0) {
                runningBodiless.add(method.name + method.desc);
            }
            if ((method.access & Opcodes.ACC_NATIVE) != 0) {
                runningNative.add(method.name + method.desc);
            }
        }

        for (MethodNode method : mixed.methods) {
            String key = method.name + method.desc;
            boolean isNative = (method.access & Opcodes.ACC_NATIVE) != 0;
            if (runningMethods.contains(key) && runningNative.contains(key) != isNative) {
                throw new SplitException(running.name.replace('/', '.') + "." + method.name + (isNative
                        ? " runs a mod's code in place of its native code, which comes back only as the game starts"
                        : " is native, and a mod's code takes its place only as the game starts"), true);
            }
        }
        Set<String> gainedConstructors = new HashSet<>(Linker.getAddedConstructors());
        for (String key : batchMoved) {
            if (key.contains("<init>")) {
                gainedConstructors.add(key);
            }
        }

        Predicate<MethodNode> inRunning = m -> runningMethods.contains(m.name + m.desc)
                && runningStatic.contains(m.name + m.desc) == ((m.access & Opcodes.ACC_STATIC) != 0)
                && runningBodiless.contains(m.name + m.desc) == ((m.access & Opcodes.ACC_ABSTRACT) != 0)
                && !gainedConstructors.contains(running.name + m.name + m.desc);
        Set<String> addedFields = new HashSet<>();
        List<FieldNode> holderFields = new ArrayList<>();
        Set<String> runningStaticFields = new HashSet<>();
        for (FieldNode field : running.fields) {
            if ((field.access & Opcodes.ACC_STATIC) != 0) {
                runningStaticFields.add(field.name + field.desc);
            }
        }
        for (FieldNode field : mixed.fields) {
            if (!runningFields.contains(field.name + field.desc)
                    || runningStaticFields.contains(field.name + field.desc)
                    != ((field.access & Opcodes.ACC_STATIC) != 0)) {
                addedFields.add(field.name + field.desc);
                holderFields.add(field);
            }
        }
        String lookedUp = LookedUpFields.find(running, mixed, holderFields, classBytes);
        if (lookedUp != null) {
            throw new SplitException("a mod looks up " + lookedUp + ", which it adds to " + running.name
                    + ", through a method handle, which finds the class's own fields alone", true);
        }
        Map<String, MethodNode> addedConstructors = new LinkedHashMap<>();
        Map<String, MethodNode> mixedMethods = new LinkedHashMap<>();
        Map<String, MethodNode> addedMethods = new LinkedHashMap<>();

        List<String> abstractAdded = new ArrayList<>();
        for (MethodNode method : mixed.methods) {
            mixedMethods.put(method.name + method.desc, method);
            if (!inRunning.test(method)) {
                if ((method.access & Opcodes.ACC_ABSTRACT) != 0 && (running.access & (Opcodes.ACC_INTERFACE
                        | Opcodes.ACC_ABSTRACT)) != 0) {
                    abstractAdded.add(method.name + method.desc);
                    continue;
                }

                if ((method.access & Opcodes.ACC_ABSTRACT) != 0 && runningMethods.contains(method.name + method.desc)
                        && !runningStatic.contains(method.name + method.desc)) {
                    continue;
                }
                if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    throw new SplitException(running.name + "." + method.name + " is abstract or native and cannot be"
                            + " moved to a sidecar");
                }
                if (method.name.equals("<init>")) {
                    addedConstructors.put(method.desc, method);
                    continue;
                }
                addedMethods.put(method.name + method.desc, method);
            }
        }
        Set<String> ducks = DuckParents.close(mixed.interfaces, running.interfaces, running.superName, classBytes);
        DuckFields.reach(mixed, ducks, classBytes);
        Set<String> allDucks = new HashSet<>(Linker.getDucks());
        allDucks.addAll(ducks);
        allDucks.addAll(batchDucks);

        Set<String> fromParents = ducks.isEmpty() ? Set.of() : InheritedMethods.find(mixed.superName, mixedOf);
        Map<String, Map<String, String>> privatesOf = new HashMap<>();
        for (String duck : ducks) {
            byte[] bytes = classBytes.apply(duck);
            if (bytes == null) {
                continue;
            }
            List<MethodNode> inDuck = read(bytes).methods;

            Set<String> fromBelow = InheritedMethods.findBelow(mixed.interfaces, mixed.superName, duck, name -> {
                byte[] now = mixedOf.apply(name);
                return now != null ? now : classBytes.apply(name);
            });

            Map<String, String> moved = new HashMap<>();
            for (MethodNode inherited : inDuck) {
                if ((inherited.access & Opcodes.ACC_PRIVATE) != 0 && !inherited.name.startsWith("<")) {
                    moved.put(inherited.name + inherited.desc,
                            inherited.name + "$" + duck.substring(duck.lastIndexOf('/') + 1));
                }
            }
            for (MethodNode inherited : inDuck) {
                String renamed = moved.get(inherited.name + inherited.desc);
                boolean concrete = (inherited.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC
                        | Opcodes.ACC_PRIVATE)) == 0
                        && !inherited.name.equals("<clinit>");
                if (renamed != null) {
                    reachMoved(inherited, duck, running.name, moved);
                    inherited.name = renamed;
                    addedMethods.putIfAbsent(renamed + inherited.desc, inherited);
                } else if (concrete && !mixedMethods.containsKey(inherited.name + inherited.desc)
                        && !fromParents.contains(inherited.name + inherited.desc)
                        && !fromBelow.contains(inherited.name + inherited.desc)) {
                    reachMoved(inherited, duck, running.name, moved);
                    addedMethods.putIfAbsent(inherited.name + inherited.desc, inherited);
                }
            }
            privatesOf.put(duck, moved);
        }
        moveSuperDefaults(ducks, privatesOf, running.name, mixedMethods.values(), addedMethods, classBytes);
        WrittenFinals.Routes routes = WrittenFinals.find(running, mixed, classBytes);

        if (runningFields.contains(FieldInitializers.DELEGATED)) {
            routes.throughWriter().add(FieldInitializers.DELEGATED);
        }
        Set<String> written = routes.inHolder();
        for (FieldNode field : running.fields) {
            if (written.contains(field.name + field.desc)) {
                addedFields.add(field.name + field.desc);
                holderFields.add(field);
            }
        }
        Set<String> declared = new HashSet<>(runningFields);
        declared.addAll(runningMethods);
        ClassSplit split = new ClassSplit(running.name, addedFields, addedElsewhere, addedMethods, declared,
                findStillFinal(running), written, routes.throughWriter(), running.fields,
                running.superName, classBytes);

        ClassNode out = new ClassNode();
        running.accept(out);

        Set<String> inner = new HashSet<>();
        out.innerClasses.forEach(listed -> inner.add(listed.name));
        for (InnerClassNode listed : mixed.innerClasses) {
            if (inner.add(listed.name)) {
                out.innerClasses.add(listed);
            }
        }

        Set<String> mixedMixins = new HashSet<>();

        Set<String> mixedMasked = new HashSet<>();
        for (MethodNode method : mixed.methods) {
            mixedMasked.add(GeneratedNames.mask(method.name) + method.desc);
            String merged = GeneratedNames.findMergedFrom(method.visibleAnnotations);
            if (merged != null) {
                mixedMixins.add(merged);
            }
        }

        Set<String> leftMods = new HashSet<>();
        for (MethodNode method : out.methods) {
            String merged = GeneratedNames.findMergedFrom(method.visibleAnnotations);
            String mod = merged == null || mixedMixins.contains(merged) ? null
                    : Linker.findMixinOwner(merged.replace('.', '/'));
            if (mod != null) {
                leftMods.add(mod);
            }
        }
        List<String> lost = new ArrayList<>();
        List<String> stubbed = new ArrayList<>();
        List<MethodNode> bodies = new ArrayList<>();
        boolean rehashes = false;
        if (HandlerGuards.ENABLED) {
            HandlerSites.noteAddedSaves(mixed, addedMethods.keySet());
        }
        for (MethodNode shape : out.methods) {
            MethodNode body = new MethodNode(shape.access, shape.name, shape.desc, shape.signature,
                    shape.exceptions.toArray(String[]::new));

            body.visibleAnnotations = shape.visibleAnnotations;
            body.invisibleAnnotations = shape.invisibleAnnotations;
            MethodNode from = mixedMethods.get(shape.name + shape.desc);
            if (from == null || !inRunning.test(from)) {
                String merged = GeneratedNames.findMergedFrom(shape.visibleAnnotations);
                if (merged != null && !mixedMixins.contains(merged)) {
                    body.visibleAnnotations = GeneratedNames.renameMergedMarks(shape.visibleAnnotations);
                }

                if ((shape.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                    bodies.add(body);
                    continue;
                }

                stubbed.add(shape.name + shape.desc);

                if (HandlerFallbacks.isLost(shape.name, merged, mixedMixins, leftMods)
                        && (shape.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                        && !shape.name.equals("<clinit>")) {
                    if ((merged != null || leftMods.isEmpty())
                            && mixedMasked.contains(GeneratedNames.mask(shape.name) + shape.desc)) {
                        lost.add(shape.name);
                    }
                    shape.accept(new CodeOnly(body));
                    bodies.add(body);
                    continue;
                }
                MethodNode inherited = Overrides.findInherited(running, shape, classBytes);
                inherited = inherited != null ? inherited : Overrides.findInheritedMixed(running, shape, mixedOf);
                if (shape.name.equals("<clinit>")) {
                    body.instructions.add(new InsnNode(Opcodes.RETURN));
                } else if (inherited != null) {
                    inherited.accept(new CodeOnly(body));
                    rehashes |= HASHING.contains(shape.name + shape.desc) && !Overrides.callsInherited(shape);
                } else if (BodyMarks.injectCallback(shape)) {
                    body.instructions.add(new InsnNode(Opcodes.RETURN));
                    BodyMarks.prependSkipNotice(body, running.name);
                } else if (HandlerFallbacks.bridgeToPresent(body, shape, running.name, mixedMethods)) {
                } else if (HandlerFallbacks.passThrough(body, shape)
                        || HandlerFallbacks.passThroughWrapped(body, shape)) {
                    BodyMarks.prependSkipNotice(body, running.name);
                } else {
                    shape.accept(new CodeOnly(body));

                    String mixin = BodyMarks.isJdkOnly(shape) ? null
                            : GeneratedNames.findMixinOf(shape.visibleAnnotations);
                    BodyMarks.prependReachNotice(body, running.name, mixin == null ? "" : mixin);
                }
            } else {
                from.accept(new CodeOnly(body));

                if (GeneratedNames.findMergedFrom(from.visibleAnnotations) != null
                        && GeneratedNames.findMergedFrom(body.visibleAnnotations) == null) {
                    body.visibleAnnotations = from.visibleAnnotations;
                }
                split.rewrite(body, false);

                if ((from.access & Opcodes.ACC_SYNCHRONIZED) != 0 && (shape.access & Opcodes.ACC_SYNCHRONIZED) == 0) {
                    split.holdLock(body, (shape.access & Opcodes.ACC_STATIC) != 0);
                }
                if (body.name.equals("<init>") && !addedFields.isEmpty()) {
                    BodyMarks.markMade(body, running);
                }
                rehashes |= HASHING.contains(shape.name + shape.desc) && Overrides.callsInherited(shape)
                        && !Overrides.callsInherited(from);
            }
            bodies.add(body);
        }
        out.methods = bodies;
        HandlerFallbacks.tellLost(running.name, lost);
        OldClasses.dropComponentTypes(out);

        ClassNode side = new ClassNode();
        side.visit(mixed.version, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, split.sidecar, null,
                "java/lang/Object", null);
        List<String> moved = new ArrayList<>();
        Set<String> movedInstance = new HashSet<>();
        for (MethodNode added : addedMethods.values()) {
            if ((added.access & Opcodes.ACC_STATIC) == 0) {
                movedInstance.add(added.name + split.makeStaticDescriptor(added));
            }
            MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | (added.access & (
                    Opcodes.ACC_SYNTHETIC | Opcodes.ACC_VARARGS)),
                    added.name, split.makeStaticDescriptor(added), null, added.exceptions.toArray(String[]::new));
            added.accept(new CodeOnly(method));
            split.rewrite(method, true);
            if ((added.access & Opcodes.ACC_SYNCHRONIZED) != 0) {
                split.holdLock(method, (added.access & Opcodes.ACC_STATIC) != 0);
            }
            side.methods.add(method);
            moved.add(added.name + added.desc);
        }
        moved.addAll(abstractAdded);
        addedConstructors.keySet().forEach(desc -> gainedConstructors.add(running.name + "<init>" + desc));
        for (MethodNode init : findExpanded(matched, addedConstructors.keySet())) {
            MethodNode construct = Adoption.makeAddedConstruct(mixed, init, gainedConstructors);
            if (construct == null) {
                throw new SplitException(running.name + " gains a constructor " + init.desc + " too odd to move");
            }
            split.rewrite(construct, true);
            side.methods.add(construct);
            moved.add(construct.name + construct.desc);
        }
        Set<String> allMoved = new HashSet<>(Linker.getMoved());
        allMoved.addAll(batchMoved);
        Set<String> notMoved = new HashSet<>(declared);
        notMoved.addAll(addedMethods.keySet());
        Adoption.rewriteAddedNews(out, gainedConstructors);
        Adoption.rewriteAddedNews(side, gainedConstructors);
        Set<String> adopted = Linker.getAdopted();
        Adoption.rewriteAdoptedNews(out, adopted);
        Adoption.rewriteAdoptedNews(side, adopted);
        DuckBridge.rewriteInheritedMoved(out, running.name, allMoved, notMoved);
        DuckBridge.rewriteInheritedMoved(side, running.name, allMoved, notMoved);
        AccessBridge.rewriteOpened(out, running.name, Linker.getOpenings());
        AccessBridge.addReferenceBodies(side, Linker.getOpenings());
        AccessBridge.rewriteOpened(side, running.name, Linker.getOpenings());
        DuckBridge.rewrite(out, allDucks, allMoved);
        DuckBridge.rewrite(side, allDucks, allMoved);
        AccessBridge.eraseSites(out, Linker.getOpenings());
        AccessBridge.eraseSites(side, Linker.getOpenings());
        ReflectionBridge.rewrite(out);
        ReflectionBridge.rewrite(side);

        if (HandlerGuards.ENABLED) {
            HandlerSites.makeSites(running.name, out, false);
        }

        List<String> missing = SelfCalls.findMissing(out, mixedOf);
        if (!missing.isEmpty()) {
            throw new SplitException("it would call members of its own it does not have: " + missing);
        }

        byte[] target = OldClasses.write(out, mixed.version, new ClassReader(runningBytes), ClassWriter.COMPUTE_MAXS,
                classBytes);
        return new Result(LambdaSites.rewrite(target),
                LambdaSites.rewrite(OldClasses.write(side, side.version, null, ClassWriter.COMPUTE_MAXS, classBytes)),
                List.copyOf(moved), List.copyOf(stubbed), Set.copyOf(ducks),
                holderFields.isEmpty() ? null : split.buildFieldHolder(mixed.version, holderFields, mixed, allDucks,
                        allMoved, gainedConstructors, classBytes),
                Set.copyOf(movedInstance), rehashes);
    }

    private byte[] buildFieldHolder(int version, List<FieldNode> fields, ClassNode mixed, Set<String> ducks,
            Set<String> moved, Set<String> gained, Function<String, byte @Nullable []> classBytes)
            throws SplitException {
        String target = this.target;
        String name = target + "$hotwire$fields";
        ClassNode holder = new ClassNode();
        holder.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, name, null,
                "java/lang/Object", null);
        Set<String> added = new HashSet<>();
        for (FieldNode field : fields) {
            int access = Opcodes.ACC_PUBLIC | (field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE
                    | Opcodes.ACC_TRANSIENT));
            holder.fields.add(new FieldNode(access, field.name, field.desc, field.signature, null));
            if (!this.writtenFinals.contains(field.name + field.desc)) {
                added.add(field.name + field.desc);
            }
        }
        MethodNode init = new MethodNode(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        init.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false));
        init.instructions.add(new InsnNode(Opcodes.RETURN));
        holder.methods.add(init);
        MethodNode instance = FieldInitializers.buildInstanceInitializer(target, name, mixed, added);
        MethodNode statics = FieldInitializers.buildStaticInitializer(target, name, mixed, added);

        this.rewrite(instance, true);
        this.rewrite(statics, true);
        WrittenFinals.start(this.target, this.writtenFinals, fields, name, instance, statics);
        FieldInitializers.carryRetyped(this.target, this.runningFields, fields, name, instance, statics);
        holder.methods.add(instance);
        holder.methods.add(statics);

        Adoption.rewriteAddedNews(holder, gained);
        AccessBridge.addReferenceBodies(holder, Linker.getOpenings());
        AccessBridge.rewriteOpened(holder, target, Linker.getOpenings());
        DuckBridge.rewrite(holder, ducks, moved);
        AccessBridge.eraseSites(holder, Linker.getOpenings());
        ReflectionBridge.rewrite(holder);
        DuckBridge.eraseFields(holder, ducks);
        return OldClasses.write(holder, holder.version, null, ClassWriter.COMPUTE_MAXS, classBytes);
    }

    private static Set<String> findStillFinal(ClassNode running) {
        Set<String> still = new HashSet<>();
        running.fields.forEach(field -> {
            if ((field.access & (Opcodes.ACC_FINAL | Opcodes.ACC_STATIC)) == Opcodes.ACC_FINAL) {
                still.add(field.name + field.desc);
            }
        });
        return still;
    }

    boolean isOwnInitialization(MethodNode method, FieldInsnNode field) {
        return this.writtenFinals.contains(field.name + field.desc)
                && (field.getOpcode() == Opcodes.PUTFIELD ? method.name.equals("<init>")
                        : field.getOpcode() == Opcodes.PUTSTATIC && method.name.equals("<clinit>"));
    }

    void pushLock(InsnList into, boolean isStatic) {
        into.add(isStatic ? new LdcInsnNode(Type.getObjectType(this.target)) : new VarInsnNode(Opcodes.ALOAD, 0));
    }

    boolean isReachedAsInherited(String owner, String member) {
        return owner.equals(this.target) ? !this.declared.contains(member) : this.fromElsewhere(owner);
    }

    private boolean isBridged(String owner, String name, String desc) {
        return owner.equals(this.target) ? Linker.getOpenings().members().contains(owner + "." + name + desc)
                : Linker.getOpenings().opens(owner, name, desc);
    }

    private boolean fromElsewhere(String owner) {
        return !owner.equals(this.target)
                && !InheritedMethods.getPackageOf(owner).equals(InheritedMethods.getPackageOf(this.target))
                && !owner.startsWith("java/") && !owner.startsWith("[");
    }

    private boolean isProtectedStatic(String owner, String member) {
        if (!this.isReachedAsInherited(owner, member)) {
            return false;
        }
        Set<String> found = this.protectedStatics;
        if (found == null) {
            found = InheritedMethods.findProtectedStatics(this.target, this.superName, this.classBytes);
            this.protectedStatics = found;
        }
        return found.contains(owner + "." + member);
    }

    String makeStaticDescriptor(MethodNode method) {
        return (method.access & Opcodes.ACC_STATIC) != 0 ? method.desc : "(L" + this.target + ";"
                + method.desc.substring(1);
    }

    private static List<MethodNode> findExpanded(byte[] bytes, Set<String> descriptors) {
        if (descriptors.isEmpty()) {
            return List.of();
        }
        ClassNode node = ClassNodes.read(bytes, ClassReader.EXPAND_FRAMES);
        List<MethodNode> found = new ArrayList<>();
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>") && descriptors.contains(method.desc)) {
                found.add(method);
            }
        }
        return found;
    }

    private static ClassNode read(byte[] bytes) {
        return ClassNodes.read(bytes, 0);
    }

    static final class CodeOnly extends MethodVisitor {
        CodeOnly(MethodVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public void visitParameter(String name, int access) {
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotationDefault() {
            return null;
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return null;
        }

        @Override
        public @Nullable AnnotationVisitor visitTypeAnnotation(int typeRef, TypePath typePath, String descriptor,
                boolean visible) {
            return null;
        }

        @Override
        public @Nullable AnnotationVisitor visitParameterAnnotation(int parameter, String descriptor, boolean visible) {
            return null;
        }

        @Override
        public void visitAnnotableParameterCount(int parameterCount, boolean visible) {
        }
    }

    void rewrite(MethodNode method, boolean inSidecar) {
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            switch (insn) {
                case FieldInsnNode field -> {
                    if (!(field.owner.equals(this.target) && this.addedFields.contains(field.name + field.desc))
                            && this.addedElsewhere.apply(field.owner).contains(field.name + field.desc)) {
                        method.instructions.set(field, ForeignFields.makeAccess(field));
                    } else if (field.owner.equals(this.target)
                            && this.addedFields.contains(field.name + field.desc)
                            && !(!inSidecar && this.isOwnInitialization(method, field))) {
                        method.instructions.set(field, this.makeFieldAccess(field));
                    } else if (!inSidecar && field.getOpcode() == Opcodes.PUTFIELD
                            && this.isOwnInitialization(method, field)) {
                        this.copyToHolder(method, field);
                    } else if (field.owner.equals(this.target) && field.getOpcode() == Opcodes.PUTSTATIC
                            && this.writtenInPlace.contains(field.name + field.desc)
                            && (inSidecar || !method.name.equals("<clinit>"))) {
                        method.instructions.set(field, new InvokeDynamicInsnNode(field.name, "(" + field.desc + ")V",
                                ClassSplit.FIELD, Linker.PUT_FINAL, field.desc));
                    } else if (field.owner.equals(this.target) && field.getOpcode() == Opcodes.PUTFIELD
                            && this.stillFinal.contains(field.name + field.desc)
                            && (inSidecar || !method.name.equals("<init>"))) {
                        method.instructions.set(field, new InvokeDynamicInsnNode(field.name,
                                "(L" + this.target + ";" + field.desc + ")V", ClassSplit.FIELD,
                                        Linker.PUT_FINAL, field.desc));
                    } else if (inSidecar && this.isReachedAsInherited(field.owner, field.name + field.desc)
                            && !this.isBridged(field.owner, field.name, field.desc)
                            && (field.getOpcode() == Opcodes.GETFIELD || field.getOpcode() == Opcodes.PUTFIELD)) {
                        boolean get = field.getOpcode() == Opcodes.GETFIELD;
                        String owner = "L" + field.owner + ";";
                        method.instructions.set(field, new InvokeDynamicInsnNode(field.name,
                                get ? "(" + owner + ")" + field.desc : "(" + owner + field.desc + ")V",
                                        ClassSplit.INHERITED,
                                Type.getObjectType(field.owner), get ? Linker.GET_FIELD : Linker.PUT_FIELD));
                    } else if (inSidecar
                            && (field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC)
                            && !this.isBridged(field.owner, field.name, field.desc)
                            && this.isProtectedStatic(field.owner, field.name + field.desc)) {
                        boolean get = field.getOpcode() == Opcodes.GETSTATIC;
                        method.instructions.set(field, new InvokeDynamicInsnNode(field.name,
                                get ? "()" + field.desc : "(" + field.desc + ")V", ClassSplit.INHERITED,
                                Type.getObjectType(field.owner), get ? Linker.GET_STATIC : Linker.PUT_STATIC));
                    }
                }
                case MethodInsnNode call -> {
                    if (inSidecar && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                            && this.isReachedAsInherited(call.owner, call.name + call.desc)
                            && !this.isBridged(call.owner, call.name, call.desc)
                            && !this.addedMethods.containsKey(call.name + call.desc)) {
                        method.instructions.set(call, new InvokeDynamicInsnNode(call.name,
                                "(L" + call.owner + ";" + call.desc.substring(1), ClassSplit.INHERITED,
                                Type.getObjectType(call.owner), Linker.VIRTUAL));
                    } else if (inSidecar && call.getOpcode() == Opcodes.INVOKESTATIC
                            && !this.isBridged(call.owner, call.name, call.desc)
                            && !this.addedMethods.containsKey(call.name + call.desc)
                            && this.isProtectedStatic(call.owner, call.name + call.desc)) {
                        method.instructions.set(call, new InvokeDynamicInsnNode(call.name, call.desc,
                                ClassSplit.INHERITED, Type.getObjectType(call.owner), Linker.CALL_STATIC));
                    } else if (call.owner.equals(this.target)) {
                        this.rewriteCall(method, call, inSidecar);
                    } else if (inSidecar && call.getOpcode() == Opcodes.INVOKESPECIAL && !call.name.equals("<init>")) {
                        String withReceiver = "(L" + this.target + ";" + call.desc.substring(1);
                        method.instructions.set(call,
                                new InvokeDynamicInsnNode(call.name, withReceiver, ClassSplit.SUPER,
                                Type.getObjectType(call.owner)));
                    }
                }
                case InvokeDynamicInsnNode indy -> {
                    RecordMethods.rewrite(indy, this.target, this.addedFields);
                    this.rewriteLambda(method, indy);
                    if (inSidecar) {
                        for (int i = 0; i < indy.bsmArgs.length; i++) {
                            if (indy.bsmArgs[i] instanceof Handle handle) {
                                indy.bsmArgs[i] = this.makeNestmateHandle(handle);
                            }
                        }
                    }
                }
                case LdcInsnNode ldc when inSidecar && ldc.cst instanceof Handle handle -> {
                    ldc.cst = this.makeNestmateHandle(handle);
                }
                default -> {
                }
            }
        }
    }

    void copyToHolder(MethodNode method, FieldInsnNode field) {
        Type type = Type.getType(field.desc);
        int local = method.maxLocals;
        method.maxLocals += type.getSize();
        InsnList before = new InsnList();
        before.add(new VarInsnNode(type.getOpcode(Opcodes.ISTORE), local));
        before.add(new InsnNode(Opcodes.DUP));
        before.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD), local));
        method.instructions.insertBefore(field, before);
        InsnList after = new InsnList();
        after.add(new VarInsnNode(type.getOpcode(Opcodes.ILOAD), local));
        after.add(this.makeFieldAccess(new FieldInsnNode(Opcodes.PUTFIELD, field.owner, field.name, field.desc)));
        method.instructions.insert(field, after);
    }

    Handle makeNestmateHandle(Handle handle) {
        if (handle.getTag() == Opcodes.H_INVOKESPECIAL && handle.getOwner().equals(this.target)
                && !handle.getName().equals("<init>")) {
            return new Handle(handle.isInterface() ? Opcodes.H_INVOKEINTERFACE : Opcodes.H_INVOKEVIRTUAL,
                    handle.getOwner(), handle.getName(), handle.getDesc(), handle.isInterface());
        }
        return handle;
    }

    void holdLock(MethodNode method, boolean isStatic) {
        InsnList lock = new InsnList();
        this.pushLock(lock, isStatic);
        lock.add(new InsnNode(Opcodes.MONITORENTER));
        LabelNode start = new LabelNode();
        lock.add(start);
        method.instructions.insert(lock);
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            int op = insn.getOpcode();
            if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                InsnList release = new InsnList();
                this.pushLock(release, isStatic);
                release.add(new InsnNode(Opcodes.MONITOREXIT));
                method.instructions.insertBefore(insn, release);
            }
        }
        LabelNode end = new LabelNode();
        LabelNode handler = new LabelNode();
        method.instructions.add(end);
        method.instructions.add(handler);
        Object[] locals = isStatic ? new Object[0] : new Object[] {this.target};
        method.instructions.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 1,
                new Object[] {"java/lang/Throwable"}));
        this.pushLock(method.instructions, isStatic);
        method.instructions.add(new InsnNode(Opcodes.MONITOREXIT));
        method.instructions.add(new InsnNode(Opcodes.ATHROW));
        method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
    }

    void rewriteCall(MethodNode method, MethodInsnNode call, boolean inSidecar) {
        MethodNode added = this.addedMethods.get(call.name + call.desc);
        if (added != null) {
            String descriptor = this.makeStaticDescriptor(added);

            boolean byObject = (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    || call.getOpcode() == Opcodes.INVOKEINTERFACE)
                    && (added.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) == 0
                    && !GeneratedNames.isGenerated(call.name);
            method.instructions.set(call, byObject ? new InvokeDynamicInsnNode(call.name, descriptor,
                    DuckBridge.MOVED, call.owner, call.name, call.desc, 0)
                    : inSidecar && !FieldInitializers.isInitializer(method)
                    ? new MethodInsnNode(Opcodes.INVOKESTATIC, this.sidecar, call.name, descriptor, false)
                    : new InvokeDynamicInsnNode(call.name, descriptor, ClassSplit.METHOD));
        } else if (inSidecar && call.getOpcode() == Opcodes.INVOKESPECIAL && !call.name.equals("<init>")) {
            call.setOpcode(call.itf ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL);
        }
    }

    private static void moveSuperDefaults(Set<String> ducks, Map<String, Map<String, String>> privatesOf, String target,
            Collection<MethodNode> mixed, Map<String, MethodNode> added,
            Function<String, byte @Nullable []> classBytes) {
        if (ducks.isEmpty()) {
            return;
        }
        Deque<MethodNode> open = new ArrayDeque<>(mixed);
        open.addAll(added.values());
        while (!open.isEmpty()) {
            for (AbstractInsnNode insn : open.remove().instructions) {
                if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESPECIAL
                        || !ducks.contains(call.owner)) {
                    continue;
                }
                Deque<String> above = new ArrayDeque<>(List.of(call.owner));
                MethodNode body = null;
                String holder = call.owner;
                while (body == null && !above.isEmpty()) {
                    holder = above.remove();
                    byte[] bytes = ducks.contains(holder) ? classBytes.apply(holder) : null;
                    if (bytes != null) {
                        ClassNode duck = read(bytes);
                        body = duck.methods.stream().filter(method -> method.name.equals(call.name)
                                && method.desc.equals(call.desc) && (method.access & (Opcodes.ACC_ABSTRACT
                                | Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0).findFirst().orElse(null);
                        above.addAll(duck.interfaces);
                    }
                }
                if (body == null) {
                    continue;
                }
                body.name = call.name + "$" + holder.substring(holder.lastIndexOf('/') + 1);
                if (added.putIfAbsent(body.name + body.desc, body) == null) {
                    reachMoved(body, holder, target, privatesOf.getOrDefault(holder, Map.of()));
                    open.add(body);
                }
                call.owner = target;
                call.name = body.name;
                call.itf = false;
                call.setOpcode(Opcodes.INVOKEVIRTUAL);
            }
        }
    }

    private static void reachMoved(MethodNode method, String duck, String target, Map<String, String> moved) {
        if (moved.isEmpty()) {
            return;
        }
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(duck)) {
                String name = moved.get(call.name + call.desc);
                if (name != null) {
                    call.owner = target;
                    call.name = name;
                    call.itf = false;
                    if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                        call.setOpcode(Opcodes.INVOKEVIRTUAL);
                    }
                }
            } else if (insn instanceof InvokeDynamicInsnNode indy) {
                for (int at = 0; at < indy.bsmArgs.length; at++) {
                    if (indy.bsmArgs[at] instanceof Handle handle && handle.getOwner().equals(duck)) {
                        String name = moved.get(handle.getName() + handle.getDesc());
                        if (name != null) {
                            int tag = handle.getTag() == Opcodes.H_INVOKESTATIC ? Opcodes.H_INVOKESTATIC
                                    : Opcodes.H_INVOKEVIRTUAL;
                            indy.bsmArgs[at] = new Handle(tag, target, name, handle.getDesc(), false);
                        }
                    }
                }
            }
        }
    }

    void rewriteLambda(MethodNode method, InvokeDynamicInsnNode indy) {
        if (!indy.bsm.getOwner().equals(ClassSplit.METAFACTORY) || !indy.bsm.getName().equals("metafactory")
                || !(indy.bsmArgs[1] instanceof Handle impl) || !impl.getOwner().equals(this.target)) {
            return;
        }
        MethodNode added = this.addedMethods.get(impl.getName() + impl.getDesc());
        if (added != null) {
            boolean byObject = (impl.getTag() == Opcodes.H_INVOKEVIRTUAL || impl.getTag() == Opcodes.H_INVOKEINTERFACE)
                    && (added.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) == 0
                    && !GeneratedNames.isGenerated(impl.getName());
            method.instructions.set(indy, byObject ? new InvokeDynamicInsnNode(indy.name, indy.desc,
                    DuckBridge.MOVED_LAMBDA, indy.bsmArgs[0], impl.getOwner(), impl.getName(), impl.getDesc(), 0)
                    : new InvokeDynamicInsnNode(indy.name, indy.desc, ClassSplit.LAMBDA, indy.bsmArgs[0],
                            impl.getName(), this.makeStaticDescriptor(added), indy.bsmArgs[2]));
        }
    }

    AbstractInsnNode makeFieldAccess(FieldInsnNode field) {
        String self = "L" + this.target + ";";
        return switch (field.getOpcode()) {
            case Opcodes.GETFIELD -> new InvokeDynamicInsnNode(field.name, "(" + self + ")" + field.desc,
                    ClassSplit.FIELD,
                    Linker.GET_FIELD, field.desc);
            case Opcodes.PUTFIELD -> new InvokeDynamicInsnNode(field.name, "(" + self + field.desc + ")V",
                    ClassSplit.FIELD,
                    Linker.PUT_FIELD, field.desc);
            case Opcodes.GETSTATIC -> new InvokeDynamicInsnNode(field.name, "()" + field.desc, ClassSplit.FIELD,
                    Linker.GET_STATIC, field.desc);
            default -> new InvokeDynamicInsnNode(field.name, "(" + field.desc + ")V", ClassSplit.FIELD,
                    Linker.PUT_STATIC, field.desc);
        };
    }
}
