package dev.moon.hotwire.redefine;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class GuardUnwrap {
    private static final String OPERATION = "()Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
    private static final String THREW = "$threw";

    private static final Set<String> RUNNERS = Set.of("dev/moon/hotwire/registration/OffModSaves");
    private static final Logger LOGGER = LoggerFactory.getLogger("Hotwire");
    private static final BasicValue NO_OBJECT = new BasicValue(Type.getObjectType("null"));

    private GuardUnwrap() {
    }

    static boolean apply(ClassNode node) {
        List<String> kept = new ArrayList<>();
        boolean changed = apply(node, kept);
        for (String why : kept) {
            LOGGER.info("[Hotwire] {} keeps a guard of Hotwire's as a wrapper: {}", node.name, why);
        }
        return changed;
    }

    static boolean apply(ClassNode node, List<String> kept) {
        if ((node.version & 0xFFFF) < Opcodes.V1_7 || !hasHotwireMethod(node)) {
            return false;
        }
        boolean changed = false;
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>") || method.instructions.size() == 0) {
                continue;
            }
            changed |= passBy(node, method);
            String chained = unchain(node, method);
            changed |= chained != null && chained.isEmpty();
            if (chained != null && !chained.isEmpty()) {
                kept.add(method.name + ": " + chained);
            }
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof InvokeDynamicInsnNode made && made.desc.equals(OPERATION)) {
                    String why;
                    try {
                        why = unwrap(node, method, made);
                    } catch (AnalyzerException | RuntimeException e) {
                        why = e.toString();
                    }
                    changed |= why != null && why.isEmpty();
                    if (why != null && !why.isEmpty()) {
                        kept.add(method.name + ": " + why);
                    }
                }
            }
        }
        return changed;
    }

    private static boolean hasHotwireMethod(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (method.name.contains("$hotwire$")) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String unchain(ClassNode node, MethodNode method) {
        if (!method.name.startsWith("mixinextras$bridge$") || !method.name.contains("$hotwire$")
                || !method.desc.startsWith("(" + OPERATION.substring(2) + "[Ljava/lang/Object;)")) {
            return null;
        }
        MethodInsnNode guard = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                if (guard != null) {
                    return null;
                }
                guard = call;
            } else if (insn instanceof InvokeDynamicInsnNode) {
                return null;
            }
        }
        if (guard == null || !method.name.startsWith("mixinextras$bridge$" + guard.name + "$")) {
            return null;
        }
        boolean held = guard.getOpcode() != Opcodes.INVOKESTATIC;
        if (held != ((method.access & Opcodes.ACC_STATIC) == 0)) {
            return null;
        }
        String base = guard.name.substring(guard.name.lastIndexOf('$'));
        Type answer = Type.getReturnType(guard.desc);
        MethodNode threw = findBeside(node, base + THREW, "(Ljava/lang/Throwable;)" + answer.getDescriptor(), held);
        MethodNode handler = find(node, guard.name, guard.desc);
        if (threw == null) {
            return findBeside(node, base + THREW, "(Ljava/lang/Throwable;" + guard.desc.substring(1,
                    guard.desc.indexOf(OPERATION.substring(2))) + ")" + answer.getDescriptor(), held) == null ? null
                    : "it is told what its call was given, and stands under another mod's wrap";
        }
        if (answer.getSort() != Type.VOID || handler == null || handler.tryCatchBlocks.isEmpty()) {
            return "its call answers a value, and it stands under another mod's wrap";
        }
        MethodNode before = findBeside(node, base + "$before", "()V", held);
        MethodNode beforeOrLeave = findBeside(node, base + "$before", "()Z", held);
        MethodNode afterCall = findBeside(node, base + "$after", "()V", held);
        MethodNode atEnd = findBeside(node, base + "$end", "()V", held);
        boolean itf = (node.access & Opcodes.ACC_INTERFACE) != 0;
        int first = held ? 1 : 0;
        Object[] locals = held ? new Object[] {node.name, OPERATION.substring(3, OPERATION.length() - 1),
            "[Ljava/lang/Object;"} : new Object[] {OPERATION.substring(3, OPERATION.length() - 1),
                "[Ljava/lang/Object;"};

        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode caught = new LabelNode();
        LabelNode after = new LabelNode();
        LabelNode left = new LabelNode();
        InsnList body = new InsnList();
        if (before != null) {
            body.add(makeCall(node.name, before, held, itf));
        }
        if (beforeOrLeave != null) {
            body.add(makeCall(node.name, beforeOrLeave, held, itf));
            body.add(new JumpInsnNode(Opcodes.IFNE, left));
        }
        body.add(start);
        body.add(new VarInsnNode(Opcodes.ALOAD, first));
        body.add(new VarInsnNode(Opcodes.ALOAD, first + 1));
        body.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, OPERATION.substring(3, OPERATION.length() - 1), "call",
                "([Ljava/lang/Object;)Ljava/lang/Object;", true));
        body.add(new InsnNode(Opcodes.POP));
        if (afterCall != null) {
            body.add(makeCall(node.name, afterCall, held, itf));
        }
        body.add(end);
        body.add(new JumpInsnNode(Opcodes.GOTO, after));
        body.add(caught);
        body.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 1, new Object[] {"java/lang/Throwable"}));
        if (held) {
            body.add(new VarInsnNode(Opcodes.ALOAD, 0));
            body.add(new InsnNode(Opcodes.SWAP));
        }
        body.add(new MethodInsnNode(held ? Opcodes.INVOKESPECIAL : Opcodes.INVOKESTATIC, node.name, threw.name,
                threw.desc, itf));
        body.add(after);
        body.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
        if (atEnd != null) {
            body.add(makeCall(node.name, atEnd, held, itf));
        }
        if (beforeOrLeave != null) {
            body.add(left);
            body.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
        }
        body.add(new InsnNode(Opcodes.ACONST_NULL));
        body.add(new InsnNode(Opcodes.ARETURN));
        method.instructions.clear();
        method.instructions.add(body);
        method.tryCatchBlocks.clear();
        for (TryCatchBlockNode block : handler.tryCatchBlocks) {
            method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, caught, block.type));
        }
        method.localVariables = null;
        method.maxStack = Math.max(method.maxStack, 3);

        String was = method.name;
        String named = was.replace("$hotwire$", "$");
        if (find(node, named, method.desc) != null) {
            return "";
        }
        method.name = named;
        for (MethodNode each : node.methods) {
            for (AbstractInsnNode insn : each.instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name) && call.name.equals(was)
                        && call.desc.equals(method.desc)) {
                    call.name = named;
                } else if (insn instanceof InvokeDynamicInsnNode made) {
                    for (int at = 0; at < made.bsmArgs.length; at++) {
                        if (made.bsmArgs[at] instanceof Handle handle && handle.getOwner().equals(node.name)
                                && handle.getName().equals(was) && handle.getDesc().equals(method.desc)) {
                            made.bsmArgs[at] = new Handle(handle.getTag(), handle.getOwner(), named, handle.getDesc(),
                                    handle.isInterface());
                        }
                    }
                }
            }
        }
        return "";
    }

    private static boolean passBy(ClassNode node, MethodNode method) {
        InvokeDynamicInsnNode made = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof InvokeDynamicInsnNode indy && indy.desc.endsWith(OPERATION.substring(1))) {
                made = indy;
            } else if (made == null && insn.getOpcode() >= 0 && !(insn instanceof VarInsnNode)) {
                return false;
            }
        }
        if (made == null || !(findNext(made) instanceof MethodInsnNode guard) || !guard.owner.equals(node.name)
                || !guard.name.contains("$hotwire$") || made.bsmArgs.length < 2
                || !(made.bsmArgs[1] instanceof Handle bridged) || !bridged.getOwner().equals(node.name)) {
            return false;
        }
        AbstractInsnNode last = findNext(guard);
        MethodNode handler = find(node, guard.name, guard.desc);
        MethodNode bridge = find(node, bridged.getName(), bridged.getDesc());
        if (last == null || last.getOpcode() < Opcodes.IRETURN || last.getOpcode() > Opcodes.RETURN
                || findNext(last) != null || handler == null || bridge == null) {
            return false;
        }
        String runner = findRunner(handler);
        MethodInsnNode body = null;
        for (AbstractInsnNode insn : bridge.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(node.name) && call.desc.equals(method.desc)
                    && call.name.startsWith(method.name + "$mixinextras$wrapped$")) {
                if (body != null) {
                    return false;
                }
                body = call;
            }
        }
        if (runner == null || body == null) {
            return false;
        }
        InsnList idle = new InsnList();
        LabelNode busy = new LabelNode();
        idle.add(new MethodInsnNode(Opcodes.INVOKESTATIC, runner, "isIdle", "()Z", false));
        idle.add(new JumpInsnNode(Opcodes.IFEQ, busy));
        int slot = 0;
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            idle.add(new VarInsnNode(Opcodes.ALOAD, slot++));
        }
        for (Type given : Type.getArgumentTypes(method.desc)) {
            idle.add(new VarInsnNode(given.getOpcode(Opcodes.ILOAD), slot));
            slot += given.getSize();
        }
        idle.add(new MethodInsnNode(body.getOpcode(), body.owner, body.name, body.desc, body.itf));
        idle.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
        idle.add(busy);

        idle.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
        method.instructions.insert(idle);
        method.maxStack = Math.max(method.maxStack, slot + 2);
        return true;
    }

    private static @Nullable String unwrap(ClassNode node, MethodNode method, InvokeDynamicInsnNode made)
            throws AnalyzerException {
        if (!(findNext(made) instanceof MethodInsnNode guard) || !guard.owner.equals(node.name)
                || !guard.name.contains("$hotwire$") || made.bsmArgs.length < 2
                || !(made.bsmArgs[1] instanceof Handle bridged) || !bridged.getOwner().equals(node.name)) {
            return null;
        }
        int named = guard.name.lastIndexOf('$');
        Type answer = Type.getReturnType(guard.desc);
        boolean held = guard.getOpcode() != Opcodes.INVOKESTATIC;
        String base = guard.name.substring(named);
        MethodNode threw = findBeside(node, base + THREW, "(Ljava/lang/Throwable;)" + answer.getDescriptor(), held);

        String given = guard.desc.substring(1, guard.desc.indexOf(OPERATION.substring(2)));
        boolean told = threw == null;
        if (told) {
            threw = findBeside(node, base + THREW, "(Ljava/lang/Throwable;" + given + ")" + answer.getDescriptor(),
                    held);
        }
        if (threw == null) {
            return passBySite(node, method, made, guard, bridged);
        }
        MethodNode before = findBeside(node, base + "$before", "()V", held);
        MethodNode beforeOrLeave = findBeside(node, base + "$before", "()Z", held);
        MethodNode afterCall = findBeside(node, base + "$after", "()V", held);
        MethodNode atEnd = findBeside(node, base + "$end", "()V", held);
        if ((beforeOrLeave != null || afterCall != null || atEnd != null) && answer.getSort() != Type.VOID) {
            return "its call answers a value, and it does more than catch";
        }
        MethodNode handler = find(node, guard.name, guard.desc);
        MethodNode bridge = find(node, bridged.getName(), bridged.getDesc());
        if (handler == null || bridge == null || handler.tryCatchBlocks.isEmpty() || answer.getSize() > 1) {
            return "its handler or its bridge is not as expected";
        }
        MethodInsnNode wrapped = findWrapped(bridge, guard.desc);
        if (wrapped == null) {
            return "the call it wraps is not told from its bridge";
        }

        Frame<BasicValue> at = walkTo(node, method, made);
        int taken = Type.getArgumentTypes(guard.desc).length - 1 + (held ? 1 : 0);
        if (at == null || at.getStackSize() != taken) {
            return at == null ? "the types before it are not told" : "values wait beneath its call ("
                    + (at.getStackSize() - taken) + ")";
        }
        Object[] locals = describe(at);
        Object[] taking = new Object[at.getStackSize()];
        for (int slot = 0; slot < taking.length; slot++) {
            taking[slot] = describeValue(at.getStack(slot));
        }
        boolean itf = (node.access & Opcodes.ACC_INTERFACE) != 0;

        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode caught = new LabelNode();
        LabelNode after = new LabelNode();
        LabelNode left = new LabelNode();
        InsnList direct = new InsnList();
        if (before != null) {
            direct.add(makeCall(node.name, before, held, itf));
        }
        if (beforeOrLeave != null) {
            LabelNode go = new LabelNode();
            direct.add(makeCall(node.name, beforeOrLeave, held, itf));
            direct.add(new JumpInsnNode(Opcodes.IFEQ, go));
            for (int slot = at.getStackSize() - 1; slot >= 0; slot--) {
                direct.add(new InsnNode(at.getStack(slot).getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
            }
            direct.add(new JumpInsnNode(Opcodes.GOTO, left));
            direct.add(go);
            direct.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, taking.length, taking));
        }

        int first = method.maxLocals;
        int[] kept = new int[told ? Type.getArgumentTypes("(" + given + ")V").length : 0];
        List<Object> withKept = new ArrayList<>(List.of(locals));
        BasicValue[] values = new BasicValue[kept.length];
        for (int index = 0; index < kept.length; index++) {
            values[index] = at.getStack(at.getStackSize() - kept.length + index);
            if (values[index].getType() == null || Opcodes.NULL.equals(describeValue(values[index]))) {
                return "what its call is given is not told by type";
            }
        }
        for (int slots = countSlots(withKept); kept.length > 0 && slots < first; slots++) {
            withKept.add(Opcodes.TOP);
        }

        for (int index = kept.length - 1, slot = first; index >= 0; index--) {
            kept[index] = slot;
            slot += values[index].getSize();
            method.maxLocals = slot;
            direct.add(new VarInsnNode(values[index].getType().getOpcode(Opcodes.ISTORE), kept[index]));
            withKept.add(describeValue(values[index]));
        }
        for (int index = 0; index < kept.length; index++) {
            direct.add(new VarInsnNode(values[index].getType().getOpcode(Opcodes.ILOAD), kept[index]));
        }
        direct.add(start);
        direct.add(new MethodInsnNode(wrapped.getOpcode(), wrapped.owner, wrapped.name, wrapped.desc, wrapped.itf));
        if (afterCall != null) {
            direct.add(makeCall(node.name, afterCall, held, itf));
        }
        direct.add(end);
        if (held) {
            if (answer.getSort() != Type.VOID) {
                direct.add(new InsnNode(Opcodes.SWAP));
            }
            direct.add(new InsnNode(Opcodes.POP));
        }

        Object[] stack = answer.getSort() == Type.VOID ? new Object[0] : new Object[] {describe(answer)};
        direct.add(new JumpInsnNode(Opcodes.GOTO, after));
        direct.add(caught);
        direct.add(new FrameNode(Opcodes.F_FULL, withKept.size(), withKept.toArray(), 1,
                new Object[] {"java/lang/Throwable"}));
        if (held) {
            direct.add(new VarInsnNode(Opcodes.ALOAD, 0));
            direct.add(new InsnNode(Opcodes.SWAP));
        }
        for (int index = 0; index < kept.length; index++) {
            direct.add(new VarInsnNode(values[index].getType().getOpcode(Opcodes.ILOAD), kept[index]));
        }
        direct.add(new MethodInsnNode(held ? Opcodes.INVOKESPECIAL : Opcodes.INVOKESTATIC, node.name, threw.name,
                threw.desc, itf));
        direct.add(after);

        makeNextWhole(node.name, method, guard);
        boolean framed = findFramed(guard) != null;
        boolean more = atEnd != null || beforeOrLeave != null;
        if (more || !framed) {
            direct.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, stack.length, stack));
        }
        if (atEnd != null) {
            direct.add(makeCall(node.name, atEnd, held, itf));
        }
        if (beforeOrLeave != null) {
            direct.add(left);
            if (!framed) {
                direct.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, 0, new Object[0]));
            }
        }
        method.instructions.insert(guard, direct);
        method.instructions.remove(made);
        method.instructions.remove(guard);

        List<TryCatchBlockNode> blocks = new ArrayList<>();
        for (TryCatchBlockNode block : handler.tryCatchBlocks) {
            blocks.add(new TryCatchBlockNode(start, end, caught, block.type));
        }
        method.tryCatchBlocks.addAll(0, blocks);
        method.maxStack = Math.max(method.maxStack, at.getStackSize() + 2 + 2 * kept.length);
        return "";
    }

    private static @Nullable String passBySite(ClassNode node, MethodNode method, InvokeDynamicInsnNode made,
            MethodInsnNode guard, Handle bridged) throws AnalyzerException {
        MethodNode handler = find(node, guard.name, guard.desc);
        MethodNode bridge = find(node, bridged.getName(), bridged.getDesc());
        String runner = handler == null ? null : findRunner(handler);
        if (runner == null || bridge == null) {
            return null;
        }
        Type answer = Type.getReturnType(guard.desc);
        boolean held = guard.getOpcode() != Opcodes.INVOKESTATIC;
        MethodInsnNode wrapped = findWrapped(bridge, guard.desc);
        if (wrapped == null || (held && answer.getSize() > 1)) {
            return "the call it wraps is not told from its bridge";
        }
        Frame<BasicValue> at = walkTo(node, method, made);
        int taken = Type.getArgumentTypes(guard.desc).length - 1 + (held ? 1 : 0);
        if (at == null || at.getStackSize() < taken) {
            return "the types before it are not told";
        }
        Object[] locals = describe(at);
        List<Object> waiting = new ArrayList<>();
        for (int slot = 0; slot < at.getStackSize(); slot++) {
            Object value = describeValue(at.getStack(slot));
            if (Opcodes.TOP.equals(value)) {
                return "a value waiting beneath it is not told by type";
            }
            waiting.add(value);
        }
        List<Object> joined = new ArrayList<>(waiting.subList(0, waiting.size() - taken));
        if (answer.getSort() != Type.VOID) {
            joined.add(describe(answer));
        }

        LabelNode busy = new LabelNode();
        LabelNode join = new LabelNode();
        InsnList idle = new InsnList();
        idle.add(new MethodInsnNode(Opcodes.INVOKESTATIC, runner, "isIdle", "()Z", false));
        idle.add(new JumpInsnNode(Opcodes.IFEQ, busy));
        idle.add(new MethodInsnNode(wrapped.getOpcode(), wrapped.owner, wrapped.name, wrapped.desc, wrapped.itf));
        if (held) {
            if (answer.getSort() != Type.VOID) {
                idle.add(new InsnNode(Opcodes.SWAP));
            }
            idle.add(new InsnNode(Opcodes.POP));
        }
        idle.add(new JumpInsnNode(Opcodes.GOTO, join));
        idle.add(busy);
        idle.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, waiting.size(), waiting.toArray()));
        makeNextWhole(node.name, method, guard);
        boolean framed = findFramed(guard) != null;
        method.instructions.insertBefore(made, idle);
        InsnList after = new InsnList();
        after.add(join);
        if (!framed) {
            after.add(new FrameNode(Opcodes.F_FULL, locals.length, locals, joined.size(), joined.toArray()));
        }
        method.instructions.insert(guard, after);
        method.maxStack = Math.max(method.maxStack, at.getStackSize() + 2);
        return "";
    }

    private static @Nullable String findRunner(MethodNode handler) {
        String runner = null;
        for (AbstractInsnNode insn : handler.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (runner != null || !RUNNERS.contains(call.owner) || !call.name.equals("run")) {
                    return null;
                }
                runner = call.owner;
            }
        }
        return runner;
    }

    private static @Nullable MethodInsnNode findWrapped(MethodNode bridge, String guard) {
        Type[] handed = Type.getArgumentTypes(guard);
        MethodInsnNode found = null;
        for (AbstractInsnNode insn : bridge.instructions) {
            if (insn instanceof MethodInsnNode call) {
                List<Type> takes = new ArrayList<>();
                if (call.getOpcode() != Opcodes.INVOKESTATIC) {
                    takes.add(Type.getObjectType(call.owner));
                }
                takes.addAll(List.of(Type.getArgumentTypes(call.desc)));
                boolean same = takes.size() == handed.length - 1
                        && Type.getReturnType(call.desc).equals(Type.getReturnType(guard));
                for (int at = 0; same && at < takes.size(); at++) {
                    boolean itsObject = at == 0 && call.getOpcode() != Opcodes.INVOKESTATIC;
                    same = itsObject ? handed[0].getSort() == Type.OBJECT : takes.get(at).equals(handed[at]);
                }
                if (same && found != null) {
                    return null;
                }
                found = same ? call : found;
            }
        }
        return found;
    }

    private static @Nullable MethodNode findBeside(ClassNode node, String ending, String desc, boolean held) {
        for (MethodNode each : node.methods) {
            if (each.name.endsWith(ending) && each.desc.equals(desc)
                    && ((each.access & Opcodes.ACC_STATIC) == 0) == held) {
                return each;
            }
        }
        return null;
    }

    private static InsnList makeCall(String owner, MethodNode beside, boolean held, boolean itf) {
        InsnList call = new InsnList();
        if (held) {
            call.add(new VarInsnNode(Opcodes.ALOAD, 0));
        }
        call.add(new MethodInsnNode(held ? Opcodes.INVOKESPECIAL : Opcodes.INVOKESTATIC, owner, beside.name,
                beside.desc, itf));
        return call;
    }

    private static @Nullable MethodNode find(ClassNode node, String name, String desc) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    private static @Nullable AbstractInsnNode findNext(AbstractInsnNode insn) {
        AbstractInsnNode next = insn.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }

    private static @Nullable LabelNode findFramed(AbstractInsnNode insn) {
        LabelNode label = null;
        for (AbstractInsnNode next = insn.getNext(); next != null && next.getOpcode() < 0; next = next.getNext()) {
            if (next instanceof LabelNode here) {
                label = here;
            } else if (next instanceof FrameNode) {
                return label;
            }
        }
        return null;
    }

    private static void makeNextWhole(String owner, MethodNode method, AbstractInsnNode insn) {
        List<Object> locals = null;
        FrameNode next = null;
        for (AbstractInsnNode each : method.instructions) {
            if (each.equals(insn)) {
                next = findFrameAfter(each);
                if (next == null) {
                    return;
                }
            }
            if (each instanceof FrameNode frame) {
                locals = fold(owner, method, locals, frame);
                if (frame.equals(next)) {
                    List<Object> stack = frame.type == Opcodes.F_FULL || frame.type == Opcodes.F_SAME1
                            ? frame.stack : List.of();
                    frame.type = Opcodes.F_FULL;
                    frame.local = new ArrayList<>(locals);
                    frame.stack = new ArrayList<>(stack);
                    return;
                }
            }
        }
    }

    private static @Nullable FrameNode findFrameAfter(AbstractInsnNode insn) {
        for (AbstractInsnNode next = insn.getNext(); next != null; next = next.getNext()) {
            if (next instanceof FrameNode frame) {
                return frame;
            }
        }
        return null;
    }

    private static List<Object> fold(String owner, MethodNode method, @Nullable List<Object> before,
            FrameNode frame) {
        List<Object> locals = new ArrayList<>(before == null ? describeStart(owner, method) : before);
        switch (frame.type) {
            case Opcodes.F_FULL, Opcodes.F_NEW -> {
                locals.clear();
                locals.addAll(frame.local);
            }
            case Opcodes.F_APPEND -> locals.addAll(frame.local);
            case Opcodes.F_CHOP -> {
                for (int cut = 0; cut < frame.local.size() && !locals.isEmpty(); cut++) {
                    locals.remove(locals.size() - 1);
                }
            }
            default -> {
            }
        }
        return locals;
    }

    private static List<Object> describeStart(String owner, MethodNode method) {
        List<Object> locals = new ArrayList<>();
        if ((method.access & Opcodes.ACC_STATIC) == 0) {
            locals.add(owner);
        }
        for (Type argument : Type.getArgumentTypes(method.desc)) {
            locals.add(describe(argument));
        }
        return locals;
    }

    private static Object describe(Type type) {
        return switch (type.getSort()) {
            case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> Opcodes.INTEGER;
            case Type.FLOAT -> Opcodes.FLOAT;
            case Type.LONG -> Opcodes.LONG;
            case Type.DOUBLE -> Opcodes.DOUBLE;
            default -> type.getInternalName();
        };
    }

    private static @Nullable Frame<BasicValue> walkTo(ClassNode node, MethodNode method, AbstractInsnNode target)
            throws AnalyzerException {
        List<Object> locals = null;
        FrameNode nearest = null;
        for (AbstractInsnNode each : method.instructions) {
            if (each.equals(target)) {
                break;
            }
            if (each instanceof FrameNode frame) {
                locals = fold(node.name, method, locals, frame);
                nearest = frame;
            }
        }
        if (locals == null) {
            locals = describeStart(node.name, method);
        }
        Frame<BasicValue> frame = new Frame<>(method.maxLocals + 2, method.maxStack + 4);
        Types types = new Types();
        int slot = 0;
        for (Object local : locals) {
            BasicValue value = read(local);
            if (value == null) {
                return null;
            }
            frame.setLocal(slot++, value);
            if (value.getSize() == 2) {
                frame.setLocal(slot++, BasicValue.UNINITIALIZED_VALUE);
            }
        }
        while (slot < method.maxLocals + 2) {
            frame.setLocal(slot++, BasicValue.UNINITIALIZED_VALUE);
        }
        if (nearest != null && (nearest.type == Opcodes.F_FULL || nearest.type == Opcodes.F_SAME1)) {
            for (Object held : nearest.stack) {
                BasicValue value = read(held);
                if (value == null) {
                    return null;
                }
                frame.push(value);
            }
        }
        for (AbstractInsnNode each = nearest == null ? method.instructions.getFirst() : nearest.getNext();
                each != null && !each.equals(target); each = each.getNext()) {
            if (each.getOpcode() == Opcodes.JSR || each.getOpcode() == Opcodes.RET) {
                return null;
            }
            if (each.getOpcode() >= 0) {
                frame.execute(each, types);
            }
        }
        return frame;
    }

    private static @Nullable BasicValue read(Object described) {
        if (described instanceof String name) {
            return new BasicValue(Type.getObjectType(name));
        }
        if (Opcodes.INTEGER.equals(described)) {
            return BasicValue.INT_VALUE;
        } else if (Opcodes.FLOAT.equals(described)) {
            return BasicValue.FLOAT_VALUE;
        } else if (Opcodes.LONG.equals(described)) {
            return BasicValue.LONG_VALUE;
        } else if (Opcodes.DOUBLE.equals(described)) {
            return BasicValue.DOUBLE_VALUE;
        } else if (Opcodes.NULL.equals(described)) {
            return NO_OBJECT;
        } else if (Opcodes.TOP.equals(described)) {
            return BasicValue.UNINITIALIZED_VALUE;
        }
        return null;
    }

    private static int countSlots(List<Object> locals) {
        int slots = 0;
        for (Object local : locals) {
            slots += Opcodes.LONG.equals(local) || Opcodes.DOUBLE.equals(local) ? 2 : 1;
        }
        return slots;
    }

    private static Object describeValue(BasicValue value) {
        if (value.getType() == null) {
            return Opcodes.TOP;
        }
        return value.getType().getInternalName().equals("null") ? Opcodes.NULL : describe(value.getType());
    }

    private static Object[] describe(Frame<BasicValue> frame) {
        List<Object> locals = new ArrayList<>();
        for (int slot = 0; slot < frame.getLocals(); slot++) {
            BasicValue value = frame.getLocal(slot);
            locals.add(describeValue(value));
            slot += value.getType() == null ? 0 : value.getSize() - 1;
        }
        while (!locals.isEmpty() && Opcodes.TOP.equals(locals.get(locals.size() - 1))) {
            locals.remove(locals.size() - 1);
        }
        return locals.toArray();
    }

    private static final class Types extends BasicInterpreter {
        Types() {
            super(Opcodes.ASM9);
        }

        @Override
        public @Nullable BasicValue newValue(@Nullable Type type) {
            if (type != null && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
                return new BasicValue(type);
            }
            return super.newValue(type);
        }

        @Override
        public BasicValue newOperation(AbstractInsnNode insn) throws AnalyzerException {
            return insn.getOpcode() == Opcodes.ACONST_NULL ? NO_OBJECT : super.newOperation(insn);
        }

        @Override
        public BasicValue binaryOperation(AbstractInsnNode insn, BasicValue first, BasicValue second)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.AALOAD && first.getType() != null
                    && first.getType().getSort() == Type.ARRAY) {
                Type inner = Type.getType(first.getType().getDescriptor().substring(1));
                return new BasicValue(inner);
            }
            return super.binaryOperation(insn, first, second);
        }
    }
}
