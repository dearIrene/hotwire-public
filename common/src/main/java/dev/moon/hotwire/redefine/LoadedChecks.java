package dev.moon.hotwire.redefine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

public final class LoadedChecks {
    static final Set<String> ASKS = Set.of("isModLoaded", "isLoaded", "getModContainer");

    public static final String CLASS = "class:";

    static final int REACH = 6;

    private static final int CHAIN = 3;
    static final java.util.regex.Pattern MOD_ID = java.util.regex.Pattern.compile("[a-z][a-z0-9_-]{1,63}");

    private static final int BRANCH = 40;

    public enum Kind {
        SETUP,

        REMEMBERED,

        SET_ONCE,

        MADE,

        MISSING
    }

    public record Ask(String field, Kind kind) {
    }

    private LoadedChecks() {
    }

    public static List<Ask> find(byte[] bytes, Set<String> mods) {
        return find(RetainedInitializers.read(bytes), mods);
    }

    private static List<Ask> find(ClassNode node, Set<String> mods) {
        Map<String, Ask> found = new LinkedHashMap<>();

        boolean byClass = false;
        for (String id : mods) {
            byClass |= id.startsWith(CLASS);
        }
        for (MethodNode method : node.methods) {
            if (byClass) {
                for (String missing : findMissingFlags(method, node.name, mods)) {
                    found.putIfAbsent(missing, new Ask(missing, Kind.MISSING));
                }
            }
            Set<String> made = new HashSet<>();
            List<String> answers = findAnswers(method.instructions, node.name, mods, made);
            if (answers.isEmpty()) {
                continue;
            }

            for (String field : method.name.equals("<clinit>") ? List.<String>of() : answers) {
                if (made.contains(field) && isMadeOnlyThere(node, field)) {
                    found.putIfAbsent(field, new Ask(field, Kind.MADE));
                }
            }
            if (byClass) {
                continue;
            }
            boolean setup = method.name.equals("<clinit>");
            Map<String, InsnList> slices = setup
                    ? FieldInitializers.findStaticSlicesBranching(node.name, node, Set.copyOf(answers)) : Map.of();
            String guard = setup ? null : findGuard(method, node.name);
            for (String field : answers) {
                if (found.containsKey(field)) {
                    continue;
                }
                if (slices.containsKey(field)) {
                    found.putIfAbsent(field, new Ask(field, Kind.SETUP));
                } else if (isBoolean(field)) {
                    found.putIfAbsent(field, new Ask(field, guard != null ? Kind.REMEMBERED : Kind.SET_ONCE));
                }
            }
            if (guard != null) {
                found.putIfAbsent(guard, new Ask(guard, Kind.REMEMBERED));
            }
        }
        return List.copyOf(found.values());
    }

    public static Map<String, List<Ask>> findAll(byte[] bytes) {
        Set<String> asked = AskedIds.find(bytes);
        if (asked.isEmpty()) {
            return Map.of();
        }
        ClassNode node = RetainedInitializers.read(bytes);
        Map<String, List<Ask>> all = new LinkedHashMap<>();
        for (String id : asked) {
            List<Ask> asks = find(node, Set.of(id));
            if (!asks.isEmpty()) {
                all.put(id, asks);
            }
        }
        return Map.copyOf(all);
    }

    private static @Nullable MethodInsnNode findAskWithin(AbstractInsnNode constant) {
        int seen = 0;
        for (AbstractInsnNode next = constant.getNext(); next != null && seen <= REACH; next = next.getNext()) {
            if (next.getOpcode() < 0) {
                continue;
            }
            if (next instanceof MethodInsnNode call && isAsk(call)) {
                return call;
            }
            seen++;
        }
        return null;
    }

    private static boolean isAsk(MethodInsnNode call) {
        return ASKS.contains(call.name) || isLookup(call) || isListAsk(call)
                || (isYesOrNo(call.name, call.desc) && previousReal(call) instanceof LdcInsnNode ldc
                && ldc.cst instanceof String id && MOD_ID.matcher(id).matches());
    }

    static boolean isYesOrNo(String name, String desc) {
        return desc.equals(ClassBytes.YES_OR_NO) && !ClassBytes.isOfText(name);
    }

    private static boolean isListAsk(MethodInsnNode call) {
        if (!(call.name.equals("containsKey") || call.name.equals("contains"))
                || !call.desc.equals("(Ljava/lang/Object;)Z")) {
            return false;
        }
        AbstractInsnNode id = previousReal(call);
        AbstractInsnNode list = id == null ? null : previousReal(id);
        return id instanceof LdcInsnNode ldc && ldc.cst instanceof String name && MOD_ID.matcher(name).matches()
                && list != null && list.getOpcode() == Opcodes.GETSTATIC;
    }

    private static @Nullable AbstractInsnNode previousReal(AbstractInsnNode from) {
        AbstractInsnNode before = from.getPrevious();
        while (before != null && before.getOpcode() < 0) {
            before = before.getPrevious();
        }
        return before;
    }

    private static boolean isLookup(MethodInsnNode call) {
        return call.name.equals("forName") && call.owner.equals("java/lang/Class");
    }

    private static boolean isMadeOnlyThere(ClassNode node, String field) {
        int made = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof FieldInsnNode put && (put.getOpcode() == Opcodes.PUTFIELD
                        || put.getOpcode() == Opcodes.PUTSTATIC) && put.owner.equals(node.name)
                        && field.equals(put.name + put.desc)) {
                    AbstractInsnNode value = findPrevious(put);
                    if (isConstructed(put)) {
                        made++;
                    } else if (value == null || value.getOpcode() != Opcodes.ACONST_NULL) {
                        return false;
                    }
                }
            }
        }
        return made == 1;
    }

    private static boolean isConstructed(FieldInsnNode put) {
        return findPrevious(put) instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESPECIAL
                && call.name.equals("<init>");
    }

    private static @Nullable AbstractInsnNode findPrevious(AbstractInsnNode insn) {
        AbstractInsnNode back = insn.getPrevious();
        while (back != null && back.getOpcode() < 0) {
            back = back.getPrevious();
        }
        return back;
    }

    private static boolean isBoolean(String field) {
        return field.endsWith("Z") && !field.endsWith("[Z");
    }

    private static List<String> findAnswers(InsnList code, String owner, Set<String> mods, Set<String> made) {
        List<String> answers = new ArrayList<>();
        int sinceId = -1;
        int sinceAsk = -1;

        boolean chained = false;
        String askedId = null;

        boolean flagOnly = false;

        boolean byAnyName = false;
        for (AbstractInsnNode insn : code) {
            if (insn.getOpcode() < 0) {
                continue;
            }
            if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String id && sinceAsk >= 0
                    && id.equals(askedId)) {
                continue;
            }
            if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String id) {
                askedId = id;

                sinceId = mods.contains(id) || mods.contains(CLASS + id) ? 0 : -1;
                chained = sinceAsk >= 0 && sinceAsk <= CHAIN && isAskNext(insn);
                if (!chained) {
                    sinceAsk = -1;
                }
                continue;
            }
            if ((sinceId >= 0 || chained) && insn instanceof MethodInsnNode call && isAsk(call)) {
                sinceAsk = 0;
                byAnyName = isYesOrNo(call.name, call.desc) && !ASKS.contains(call.name);
                flagOnly = false;
                chained = false;
                String branched = findBranchStore(call, owner);
                if (branched != null && !answers.contains(branched)) {
                    answers.add(branched);
                }
                for (String inBranch : findYesBranchFlags(call, owner)) {
                    if (!answers.contains(inBranch)) {
                        answers.add(inBranch);
                    }
                }
            } else if (sinceAsk >= 0 && insn instanceof FieldInsnNode put && put.owner.equals(owner)
                    && (put.getOpcode() == Opcodes.PUTSTATIC
                    || (put.getOpcode() == Opcodes.PUTFIELD && isConstructed(put)))
                    && (!flagOnly || isBoolean(put.name + put.desc))) {
                if (!answers.contains(put.name + put.desc)) {
                    answers.add(put.name + put.desc);
                }
                if (isConstructed(put) && !byAnyName) {
                    made.add(put.name + put.desc);
                }

                if (isConstructed(put) || isBoolean(put.name + put.desc)) {
                    sinceAsk = -1;
                    flagOnly = false;
                } else {
                    flagOnly = true;
                }
            }
            sinceId = sinceId < 0 || ++sinceId > REACH ? -1 : sinceId;
            sinceAsk = sinceAsk < 0 || ++sinceAsk > REACH * 2 ? -1 : sinceAsk;
        }
        return answers;
    }

    private static List<String> findYesBranchFlags(MethodInsnNode ask, String owner) {
        AbstractInsnNode test = nextReal(ask);
        if (!(test instanceof JumpInsnNode jump) || jump.getOpcode() != Opcodes.IFEQ) {
            return List.of();
        }
        List<String> flags = new ArrayList<>();
        int seen = 0;
        for (AbstractInsnNode at = jump.getNext(); at != null && !jump.label.equals(at); at = at.getNext()) {
            if (++seen > BRANCH) {
                return List.of();
            }
            if (at instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC && put.owner.equals(owner)
                    && isBoolean(put.name + put.desc)) {
                flags.add(put.name + put.desc);
            }
        }
        return flags;
    }

    private static @Nullable String findBranchStore(MethodInsnNode ask, String owner) {
        AbstractInsnNode test = nextReal(ask);
        if (!(test instanceof JumpInsnNode jump)
                || (jump.getOpcode() != Opcodes.IFEQ && jump.getOpcode() != Opcodes.IFNE)) {
            return null;
        }

        AbstractInsnNode value = nextReal(jump.label);
        AbstractInsnNode store = value == null ? null : nextReal(value);
        int said = jump.getOpcode() == Opcodes.IFEQ ? Opcodes.ICONST_0 : Opcodes.ICONST_1;
        if (value != null && value.getOpcode() == said
                && store instanceof FieldInsnNode put && put.getOpcode() == Opcodes.PUTSTATIC
                && put.owner.equals(owner) && isBoolean(put.name + put.desc)) {
            return put.name + put.desc;
        }
        return null;
    }

    private static @Nullable AbstractInsnNode nextReal(AbstractInsnNode from) {
        AbstractInsnNode next = from.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next;
    }

    private static final Set<String> CATCHES_MISSING = Set.of("java/lang/ClassNotFoundException",
            "java/lang/ReflectiveOperationException", "java/lang/Exception", "java/lang/Throwable");

    private static List<String> findMissingFlags(MethodNode method, String owner, Set<String> mods) {
        List<String> flags = new ArrayList<>();
        if (method.tryCatchBlocks == null) {
            return flags;
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            if (block.type == null || !CATCHES_MISSING.contains(block.type) || !coversLookup(method, block, mods)) {
                continue;
            }
            AbstractInsnNode first = nextReal(block.handler);

            if (first != null && (first.getOpcode() == Opcodes.ASTORE || first.getOpcode() == Opcodes.POP)) {
                first = nextReal(first);
            }
            AbstractInsnNode store = first == null ? null : nextReal(first);
            if (first != null && first.getOpcode() == Opcodes.ICONST_1 && store instanceof FieldInsnNode put
                    && put.getOpcode() == Opcodes.PUTSTATIC && put.owner.equals(owner)
                    && isBoolean(put.name + put.desc) && !flags.contains(put.name + put.desc)) {
                flags.add(put.name + put.desc);
            }
        }
        return flags;
    }

    private static boolean coversLookup(MethodNode method, TryCatchBlockNode block, Set<String> mods) {
        int start = method.instructions.indexOf(block.start);
        int end = method.instructions.indexOf(block.end);
        for (int at = start; at < end; at++) {
            AbstractInsnNode insn = method.instructions.get(at);
            if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String name && mods.contains(CLASS + name)) {
                MethodInsnNode call = findAskWithin(insn);
                if (call != null && isLookup(call)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isAskNext(AbstractInsnNode constant) {
        AbstractInsnNode next = constant.getNext();
        while (next != null && next.getOpcode() < 0) {
            next = next.getNext();
        }
        return next instanceof MethodInsnNode call && isAsk(call);
    }

    private static @Nullable String findGuard(MethodNode method, String owner) {
        String read = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof FieldInsnNode field && field.owner.equals(owner)) {
                if (read == null && field.getOpcode() == Opcodes.GETSTATIC && isBoolean(field.name + field.desc)) {
                    read = field.name + field.desc;
                } else if (field.getOpcode() == Opcodes.PUTSTATIC && read != null
                        && read.equals(field.name + field.desc)) {
                    return read;
                }
            }
        }
        return null;
    }
}
